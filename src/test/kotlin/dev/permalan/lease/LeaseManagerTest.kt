// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.lease

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.testutil.FlakyBackend
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LeaseManagerTest {

    @field:TempDir
    lateinit var root: Path

    private var now = 1_000_000L
    private val ttl = 10_000L
    private val leasePath = "world/lease.json"

    private val a = Holder("id-a", "Alice")
    private val b = Holder("id-b", "Bob")
    private val c = Holder("id-c", "Carol")

    private val transports = listOf(Transport("upnp", "10.0.0.1:5000"))

    private fun backend(clock: () -> Long = { now }) = LocalFolderBackend(root, clock = clock)

    private fun manager(
        holder: Holder,
        backend: LocalFolderBackend = backend(),
        clock: () -> Long = { now },
    ) = LeaseManager(backend, leasePath, holder, ttl, clock)

    private fun storedLease(): Lease = LeaseJson.fromJson(backend().readSmall(leasePath)!!.bytes)

    private fun acquire(m: LeaseManager) = m.tryAcquire(transports, "mods-hash", "1.21.1")

    @Test
    fun `hostingSinceMillis is set on HOSTING acquire and kept on heartbeat`() {
        val m = manager(a)
        val r = acquire(m)
        assertIs<AcquireResult.Acquired>(r)
        assertEquals(now, r.lease.hostingSinceMillis)

        now += 5_000L
        assertTrue(m.heartbeat())
        val stored = storedLease()
        assertEquals(LeaseState.HOSTING, stored.state)
        assertEquals(now - 5_000L, stored.hostingSinceMillis)
    }

    @Test
    fun `takeOver takes a lease that is still alive from the host that has vanished and keeps the head`() {
        val host = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(host))
        assertTrue(host.commitHead("manifests/7.json"))
        val epoch = storedLease().epoch

        assertIs<AcquireResult.HeldBy>(acquire(manager(b)))
        val r = manager(b).takeOver(storedLease(), transports, "mods-hash", "1.21.1")
        assertIs<AcquireResult.Acquired>(r)
        assertEquals("manifests/7.json", r.lease.head)
        assertEquals(epoch + 1, storedLease().epoch)
        assertEquals(b.id, storedLease().holder?.id)
        // The old host was only cut off for a while: it must find out and not write over the new one.
        assertFalse(host.heartbeat())
        assertFalse(host.commitHead("manifests/8.json"))
        assertEquals("manifests/7.json", storedLease().head)
    }

    @Test
    fun `takeOver does not take the lease from anybody else`() {
        assertIs<AcquireResult.Acquired>(acquire(manager(a)))
        val seen = storedLease()
        assertIs<AcquireResult.Acquired>(manager(c).takeOver(seen, transports, "mods-hash", "1.21.1"))
        assertIs<AcquireResult.HeldBy>(manager(b).takeOver(seen, transports, "mods-hash", "1.21.1"))
        assertEquals(c.id, storedLease().holder?.id)
    }

    @Test
    fun `takeOver leaves the world to a host that has come back to it`() {
        val host = manager(a)
        acquire(host)
        val seen = storedLease()

        // It is saving the world in the cloud, and then it has.
        assertTrue(host.setStartPhase(LeaseManager.PHASE_CLOSING, 10))
        assertIs<AcquireResult.HeldBy>(manager(b).takeOver(seen, transports, "mods-hash", "1.21.1"))
        assertTrue(host.commitHead("manifests/8.json"))
        assertTrue(host.release())
        assertIs<AcquireResult.HeldBy>(manager(b).takeOver(seen, transports, "mods-hash", "1.21.1"))

        // It has started the game again.
        assertIs<AcquireResult.Acquired>(claimForStart(manager(a)))
        assertIs<AcquireResult.HeldBy>(manager(b).takeOver(seen, transports, "mods-hash", "1.21.1"))
        assertIs<AcquireResult.HeldBy>(manager(b).reserve(seen, "mods-hash", "1.21.1"))
        assertEquals(a.id, storedLease().holder?.id)
    }

    @Test
    fun `takeOver goes on when the host has vanished while it was saving`() {
        val host = manager(a)
        acquire(host)
        assertTrue(host.setStartPhase(LeaseManager.PHASE_CLOSING, 10))
        val seen = storedLease()
        now += ttl + 1
        assertIs<AcquireResult.Acquired>(manager(b).takeOver(seen, transports, "mods-hash", "1.21.1"))
    }

    @Test
    fun `reserve keeps the world for the next host until it can open it`() {
        val host = manager(a)
        acquire(host)
        assertTrue(host.commitHead("manifests/7.json"))
        val seen = storedLease()
        val next = manager(b)

        assertIs<AcquireResult.Acquired>(next.reserve(seen, "mods-hash", "1.21.1"))
        assertEquals(LeaseState.STARTING, storedLease().state)
        assertEquals(LeaseManager.PHASE_OPENING, storedLease().startPhase)
        assertTrue(storedLease().transports.isEmpty())
        assertFalse(host.heartbeat())
        // The host's own lease would have expired by now.
        repeat(4) {
            now += ttl - 1
            assertIs<AcquireResult.HeldBy>(acquire(manager(c)))
            assertIs<AcquireResult.Acquired>(next.reserve(seen, "mods-hash", "1.21.1"))
        }

        val r = next.takeOver(seen, transports, "mods-hash", "1.21.1")
        assertIs<AcquireResult.Acquired>(r)
        assertEquals("manifests/7.json", r.lease.head)
        assertEquals(LeaseState.HOSTING, r.lease.state)
        assertEquals(transports, r.lease.transports)
        assertNull(r.lease.startPhase)
    }

    @Test
    fun `a reserved world that does not open is there for the others at once`() {
        acquire(manager(a))
        val next = manager(b)
        assertIs<AcquireResult.Acquired>(next.reserve(storedLease(), "mods-hash", "1.21.1"))
        assertTrue(next.release())
        assertIs<LeaseStatus.Idle>(manager(c).status())
        assertIs<AcquireResult.Acquired>(acquire(manager(c)))
    }

    @Test
    fun `a world that was taken without ever hearing so can be given back`() {
        acquire(manager(a))
        val cloud = FlakyBackend(backend())
        val next = LeaseManager(cloud, leasePath, b, ttl) { now }
        val seen = storedLease()

        cloud.loseAnswersMatching = { true }
        assertFailsWith<IOException> { next.reserve(seen, "mods-hash", "1.21.1") }
        assertEquals(b, storedLease().holder)
        cloud.clearFaults()
        assertTrue(next.release())
        assertIs<LeaseStatus.Idle>(manager(c).status())
    }

    @Test
    fun `the same when it was only to be renewed`() {
        acquire(manager(a))
        val cloud = FlakyBackend(backend())
        val next = LeaseManager(cloud, leasePath, b, ttl) { now }
        val seen = storedLease()
        assertIs<AcquireResult.Acquired>(next.reserve(seen, "mods-hash", "1.21.1"))

        now += 1_000L
        cloud.loseAnswersMatching = { true }
        assertFailsWith<IOException> { next.reserve(seen, "mods-hash", "1.21.1") }
        cloud.clearFaults()
        assertTrue(next.release())
        assertIs<LeaseStatus.Idle>(manager(c).status())
    }

    @Test
    fun `a world that could not be taken stays with its host`() {
        val host = manager(a)
        acquire(host)
        val cloud = FlakyBackend(backend())
        val next = LeaseManager(cloud, leasePath, b, ttl) { now }

        cloud.failWriteIfMatchMatching = { true }
        assertFailsWith<IOException> { next.reserve(storedLease(), "mods-hash", "1.21.1") }
        cloud.clearFaults()
        assertFalse(next.release())
        assertEquals(a, storedLease().holder)
        assertTrue(host.heartbeat())
    }

    @Test
    fun `a write that the cloud repeats by itself is no lost race`() {
        acquire(manager(a))
        val files = backend()
        val twice = object : StorageBackend by files {
            override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
                files.writeIfMatch(path, bytes, expectedEtag)
                return files.writeIfMatch(path, bytes, expectedEtag)
            }
        }
        val next = LeaseManager(twice, leasePath, b, ttl) { now }
        assertIs<AcquireResult.Acquired>(next.reserve(storedLease(), "mods-hash", "1.21.1"))
        assertEquals(b, storedLease().holder)
    }

    @Test
    fun `claimForStart keeps hostingSinceMillis null and later HOSTING acquire sets it`() {
        val m = manager(a)
        val claim = m.claimForStart("mods-hash", "1.21.1")
        assertIs<AcquireResult.Acquired>(claim)
        assertNull(claim.lease.hostingSinceMillis)

        now += 5_000L
        val hosting = acquire(m)
        assertIs<AcquireResult.Acquired>(hosting)
        assertEquals(now, hosting.lease.hostingSinceMillis)
    }

    @Test
    fun `lease JSON without hostingSinceMillis deserializes to null`() {
        val json = """
            {"epoch":1,"head":null,"holder":{"id":"id-a","name":"Alice"},"state":"HOSTING",
             "handoffTo":null,"transports":[{"type":"lan","addr":"x"}],"heartbeatMillis":1,
             "modsHash":"m","mcVersion":"1.21.1"}
        """.trimIndent()
        val lease = LeaseJson.fromJson(json.toByteArray(Charsets.UTF_8))
        assertEquals(LeaseState.HOSTING, lease.state)
        assertNull(lease.hostingSinceMillis)
    }

    @Test
    fun statusLifecycle() {
        val m = manager(a)
        assertIs<LeaseStatus.Absent>(m.status())

        val r = acquire(m)
        assertIs<AcquireResult.Acquired>(r)
        val lease = r.lease
        assertEquals(1L, lease.epoch)
        assertNull(lease.head)
        assertEquals(a, lease.holder)
        assertEquals(LeaseState.HOSTING, lease.state)
        assertNull(lease.handoffTo)
        assertEquals(transports, lease.transports)
        assertEquals(now, lease.heartbeatMillis)
        assertEquals("mods-hash", lease.modsHash)
        assertEquals("1.21.1", lease.mcVersion)
        assertEquals(lease, m.currentLease)

        assertIs<LeaseStatus.Alive>(manager(b).status())
        now += ttl + 1
        val expired = manager(b).status()
        assertIs<LeaseStatus.Expired>(expired)
        assertEquals(1L, expired.lease.epoch)

        now += 1
        assertTrue(m.heartbeat())
        assertEquals(now, storedLease().heartbeatMillis)
        assertIs<LeaseStatus.Alive>(manager(b).status())

        now += 1
        assertTrue(m.commitHead("world/m/1.json"))
        assertEquals("world/m/1.json", storedLease().head)
        assertEquals(now, storedLease().heartbeatMillis)
        assertEquals("world/m/1.json", m.currentLease!!.head)

        now += 1
        assertTrue(m.release(handoffTo = b))
        assertNull(m.currentLease)
        val handoff = manager(c).status()
        assertIs<LeaseStatus.Handoff>(handoff)
        assertEquals(b, handoff.lease.handoffTo)
        assertEquals(a, handoff.lease.holder)
        assertEquals(LeaseState.HANDOFF, storedLease().state)
        assertFalse(m.heartbeat())

        now += ttl + 1
        assertIs<LeaseStatus.Expired>(manager(c).status())
    }

    @Test
    fun raceSixteenManagersExactlyOneAcquires() {
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { i ->
                pool.submit<AcquireResult> {
                    val self = Holder("id-$i", "Player $i")
                    val m = LeaseManager(
                        LocalFolderBackend(root),
                        leasePath,
                        self,
                        ttl,
                        { now },
                    )
                    ready.countDown()
                    start.await()
                    m.tryAcquire(transports, "mods-hash", "1.21.1")
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val results = futures.map { it.get(30, TimeUnit.SECONDS) }

            val acquired = results.filterIsInstance<AcquireResult.Acquired>()
            val heldBy = results.filterIsInstance<AcquireResult.HeldBy>()
            val lost = results.filterIsInstance<AcquireResult.LostRace>()
            assertEquals(1, acquired.size, "results: $results")
            assertEquals(threads, acquired.size + heldBy.size + lost.size, "results: $results")

            val stored = storedLease()
            assertEquals(1L, stored.epoch)
            assertEquals(acquired.single().lease, stored)
            for (h in heldBy) assertEquals(stored, h.lease)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aAcquiresThenExpiryLetsBAcquireAndATakesNoMoreWrites() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(A))

        val B = manager(b)
        val held = acquire(B)
        assertIs<AcquireResult.HeldBy>(held)
        assertEquals(1L, held.lease.epoch)

        now += ttl + 1
        val second = acquire(B)
        assertIs<AcquireResult.Acquired>(second)
        assertEquals(2L, second.lease.epoch)
        assertEquals(b, second.lease.holder)

        assertFalse(A.heartbeat())
        assertNull(A.currentLease)
        assertFalse(A.commitHead("x"))
        assertFalse(A.release())

        val stored = storedLease()
        assertEquals(2L, stored.epoch)
        assertEquals(b, stored.holder)
        assertEquals(LeaseState.HOSTING, stored.state)
        assertNull(stored.head)
        assertEquals(now, stored.heartbeatMillis)
        assertIs<LeaseStatus.Alive>(manager(c).status())
    }

    @Test
    fun handoffOnlyTargetCanAcquire() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(A))
        now += 1000
        assertTrue(A.release(handoffTo = b))

        val C = manager(c)
        val cResult = acquire(C)
        assertIs<AcquireResult.HeldBy>(cResult)
        assertEquals(a, cResult.lease.holder)

        val B = manager(b)
        val bResult = acquire(B)
        assertIs<AcquireResult.Acquired>(bResult)
        assertEquals(2L, bResult.lease.epoch)
        assertEquals(b, bResult.lease.holder)
        assertEquals(LeaseState.HOSTING, bResult.lease.state)
        assertNull(bResult.lease.handoffTo)
        assertIs<LeaseStatus.Alive>(manager(c).status())
    }

    @Test
    fun idleReleaseLetsAnyoneAcquireAndKeepsHead() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(A))
        assertTrue(A.commitHead("world/m/anterior.json"))
        now += 500
        assertTrue(A.release())

        val idle = manager(b).status()
        assertIs<LeaseStatus.Idle>(idle)
        assertEquals(LeaseState.IDLE, idle.lease.state)
        assertEquals(a, idle.lease.holder)
        assertNull(idle.lease.handoffTo)

        val C = manager(c)
        val cResult = acquire(C)
        assertIs<AcquireResult.Acquired>(cResult)
        assertEquals(2L, cResult.lease.epoch)
        assertEquals(c, cResult.lease.holder)
        assertEquals("world/m/anterior.json", cResult.lease.head)
        assertEquals("world/m/anterior.json", storedLease().head)
        assertEquals(now, cResult.lease.heartbeatMillis)
    }

    @Test
    fun sameHolderCanReacquireAfterCrashWhileFresh() {
        val A1 = manager(a)
        val first = acquire(A1)
        assertIs<AcquireResult.Acquired>(first)
        assertEquals(1L, first.lease.epoch)

        now += 100
        val A2 = manager(a)
        val second = acquire(A2)
        assertIs<AcquireResult.Acquired>(second)
        assertEquals(2L, second.lease.epoch)
        assertEquals(a, second.lease.holder)

        // the crashed instance's lease is stale
        assertFalse(A1.heartbeat())
        assertFalse(A1.commitHead("stale"))
        assertEquals(2L, storedLease().epoch)

        // fresh instance works
        assertNotNull(A2.currentLease)
        assertTrue(A2.heartbeat())
        assertTrue(A2.commitHead("world/m/2.json"))
        assertEquals("world/m/2.json", storedLease().head)
    }

    @Test
    fun foreignManagerCannotAcquireWhileAlive() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(A))
        now += ttl // exactly at ttl boundary: still fresh
        assertIs<LeaseStatus.Alive>(manager(b).status())
        val r = acquire(manager(b))
        assertIs<AcquireResult.HeldBy>(r)
        assertEquals(a, r.lease.holder)
        assertEquals(1L, storedLease().epoch)
    }

    private fun claimForStart(m: LeaseManager) = m.claimForStart("mods-hash", "1.21.1")

    @Test
    fun claimForStartWritesStartingWithEmptyTransportsAndHeartbeatsLikeHosting() {
        val A = manager(a)
        val claim = claimForStart(A)
        assertIs<AcquireResult.Acquired>(claim)
        val lease = claim.lease
        assertEquals(LeaseState.STARTING, lease.state)
        assertTrue(lease.transports.isEmpty())
        assertEquals(a, lease.holder)
        assertEquals("mods-hash", lease.modsHash)
        assertEquals("1.21.1", lease.mcVersion)
        assertEquals(lease, storedLease())
        assertIs<LeaseStatus.Alive>(manager(b).status())

        now += ttl
        assertIs<LeaseStatus.Alive>(manager(b).status())

        now += 1
        assertTrue(A.heartbeat())
        assertEquals(LeaseState.STARTING, storedLease().state)
        assertIs<LeaseStatus.Alive>(manager(b).status())

        now += ttl + 1
        assertIs<LeaseStatus.Expired>(manager(b).status())

        now += 1
        assertTrue(A.release())
        assertIs<LeaseStatus.Idle>(manager(b).status())
    }

    @Test
    fun claimForStartHeldByForeignHolderWhileFresh() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(A))

        val held = claimForStart(manager(b))
        assertIs<AcquireResult.HeldBy>(held)
        assertEquals(a, held.lease.holder)
        assertEquals(LeaseState.STARTING, held.lease.state)
        assertEquals(1L, storedLease().epoch)
    }

    @Test
    fun sameHolderTryAcquireAfterClaimTakesOverAsHosting() {
        val A = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(A))

        val next = acquire(A)
        assertIs<AcquireResult.Acquired>(next)
        assertEquals(LeaseState.HOSTING, next.lease.state)
        assertEquals(transports, next.lease.transports)
        assertEquals(2L, next.lease.epoch)
        assertEquals(2L, storedLease().epoch)
        assertEquals(LeaseState.HOSTING, storedLease().state)
        assertEquals(transports, storedLease().transports)
    }

    @Test
    fun `setStartPhase updates the held lease and refreshes heartbeat`() {
        val m = manager(a)
        val claim = m.claimForStart("mods-hash", "1.21.1")
        assertIs<AcquireResult.Acquired>(claim)
        assertNull(claim.lease.startPhase)
        assertNull(claim.lease.startProgress)

        now += 2_000L
        assertTrue(m.setStartPhase("downloading", 40))
        val downloading = storedLease()
        assertEquals("downloading", downloading.startPhase)
        assertEquals(40, downloading.startProgress)
        assertEquals(now, downloading.heartbeatMillis)
        assertEquals(downloading, m.currentLease)

        now += 1_000L
        assertTrue(m.setStartPhase("confirming", null))
        val confirming = storedLease()
        assertEquals("confirming", confirming.startPhase)
        assertNull(confirming.startProgress)
        assertEquals(now, confirming.heartbeatMillis)
        assertEquals("confirming", m.currentLease?.startPhase)

        now += 1_000L
        assertTrue(m.heartbeat())
        assertEquals("confirming", storedLease().startPhase)
    }

    @Test
    fun `setStartPhase returns false when the lease is not held`() {
        assertFalse(manager(b).setStartPhase("downloading", 10))

        val A = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(A))
        assertTrue(A.setStartPhase("downloading", 10))
        assertFalse(manager(b).setStartPhase("opening", null))
        assertEquals("downloading", storedLease().startPhase)
        assertEquals(10, storedLease().startProgress)

        assertTrue(A.release())
        assertFalse(A.setStartPhase("opening", null))
        assertEquals(LeaseState.IDLE, storedLease().state)
        assertNull(storedLease().startPhase)
        assertNull(storedLease().startProgress)

        // a manager whose epoch was taken over by the same holder's newer claim cannot publish either
        assertIs<AcquireResult.Acquired>(claimForStart(A))
        assertTrue(A.setStartPhase("downloading", 20))
        val newer = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(newer))
        assertFalse(A.setStartPhase("opening", null))
        assertNull(A.currentLease)
        assertNull(storedLease().startPhase)
    }

    @Test
    fun `HOSTING acquire and heartbeat clear startPhase and startProgress`() {
        val m = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(m))
        assertTrue(m.setStartPhase("downloading", 55))

        now += 1_000L
        val hosting = acquire(m)
        assertIs<AcquireResult.Acquired>(hosting)
        assertNull(hosting.lease.startPhase)
        assertNull(hosting.lease.startProgress)
        assertNull(storedLease().startPhase)
        assertNull(storedLease().startProgress)

        // a phase written while HOSTING is cleared by the next heartbeat
        assertTrue(m.setStartPhase("confirming", null))
        assertEquals("confirming", storedLease().startPhase)
        now += 1_000L
        assertTrue(m.heartbeat())
        assertNull(storedLease().startPhase)
        assertNull(storedLease().startProgress)
    }

    @Test
    fun `heartbeat keeps closing phase on a HOSTING lease and clears other phases`() {
        val m = manager(a)
        assertIs<AcquireResult.Acquired>(acquire(m))

        now += 1_000L
        assertTrue(m.setStartPhase(LeaseManager.PHASE_CLOSING, 35))
        now += 1_000L
        assertTrue(m.heartbeat())
        val closing = storedLease()
        assertEquals(LeaseState.HOSTING, closing.state)
        assertEquals(LeaseManager.PHASE_CLOSING, closing.startPhase)
        assertEquals(35, closing.startProgress)
        assertEquals(now, closing.heartbeatMillis)

        // Any other phase written while HOSTING is still cleared by the next heartbeat.
        assertTrue(m.setStartPhase("confirming", 20))
        now += 1_000L
        assertTrue(m.heartbeat())
        val cleared = storedLease()
        assertEquals(LeaseState.HOSTING, cleared.state)
        assertNull(cleared.startPhase)
        assertNull(cleared.startProgress)
        assertEquals(now, cleared.heartbeatMillis)
    }

    @Test
    fun `old lease JSON without startPhase and startProgress parses to nulls`() {
        val json = """
            {"epoch":1,"head":null,"holder":{"id":"id-a","name":"Alice"},"state":"HOSTING",
             "handoffTo":null,"transports":[{"type":"lan","addr":"x"}],"heartbeatMillis":1,
             "modsHash":"m","mcVersion":"1.21.1"}
        """.trimIndent()
        val lease = LeaseJson.fromJson(json.toByteArray(Charsets.UTF_8))
        assertEquals(LeaseState.HOSTING, lease.state)
        assertNull(lease.startPhase)
        assertNull(lease.startProgress)
    }

    @Test
    fun `lease JSON omits null start phase fields and writes them when set`() {
        val m = manager(a)
        assertIs<AcquireResult.Acquired>(claimForStart(m))
        val raw = String(backend().readSmall(leasePath)!!.bytes, Charsets.UTF_8)
        assertFalse(raw.contains("startPhase"))
        assertFalse(raw.contains("startProgress"))

        assertTrue(m.setStartPhase("downloading", 30))
        val rawWithPhase = String(backend().readSmall(leasePath)!!.bytes, Charsets.UTF_8)
        assertTrue(rawWithPhase.contains("\"startPhase\":\"downloading\""))
        assertTrue(rawWithPhase.contains("\"startProgress\":30"))
    }

    @Test
    fun concurrentClaimForStartExactlyOneAcquires() {
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { i ->
                pool.submit<AcquireResult> {
                    val self = Holder("id-$i", "Player $i")
                    val m = LeaseManager(
                        LocalFolderBackend(root),
                        leasePath,
                        self,
                        ttl,
                        { now },
                    )
                    ready.countDown()
                    start.await()
                    m.claimForStart("mods-hash", "1.21.1")
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val results = futures.map { it.get(30, TimeUnit.SECONDS) }

            val acquired = results.filterIsInstance<AcquireResult.Acquired>()
            val heldBy = results.filterIsInstance<AcquireResult.HeldBy>()
            val lost = results.filterIsInstance<AcquireResult.LostRace>()
            assertEquals(1, acquired.size, "results: $results")
            assertEquals(threads, acquired.size + heldBy.size + lost.size, "results: $results")
            val stored = storedLease()
            assertEquals(1L, stored.epoch)
            assertEquals(LeaseState.STARTING, stored.state)
            assertTrue(stored.transports.isEmpty())
            assertEquals(acquired.single().lease, stored)
            for (h in heldBy) assertEquals(stored, h.lease)
        } finally {
            pool.shutdownNow()
        }
    }
}
