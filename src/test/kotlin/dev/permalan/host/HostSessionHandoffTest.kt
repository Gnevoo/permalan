// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.lease.LeaseManager
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HostSessionHandoffTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-handoff"
    private val alice = Holder("id-alice", "Alice")
    private val bob = Holder("id-bob", "Bob")
    private val carol = Holder("id-carol", "Carol")
    private var now = 1_000_000L

    private fun createTinyWorld(dir: Path, seed: Int = 42, extraFile: String? = null): Path {
        Files.createDirectories(dir.resolve("region"))
        val rng = Random(seed)
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
        if (extraFile != null) {
            Files.writeString(dir.resolve(extraFile), "extra-$seed", Charsets.UTF_8)
        }
        val chunks = listOf(
            ChunkEntry(0, 12345 + seed, 2, false, rng.nextBytes(256)),
            ChunkEntry(1, 12346 + seed, 2, false, rng.nextBytes(512)),
        )
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: StorageBackend,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
    ): HostSession {
        return HostSession(
            backend = backend,
            cloudId = cloudId,
            self = alice,
            modsHash = "mods-hash",
            mcVersion = "1.21.1",
            cacheDir = cacheDir,
            prepareStaging = { staging, _ -> StagingMirror.mirror(worldDir, staging) },
            events = { events.add(it) },
            uploadIntervalMillis = 3_600_000L,
            heartbeatIntervalMillis = 3_600_000L,
            leaseClock = { now },
        )
    }

    private fun awaitNonProgressEvent(events: LinkedBlockingQueue<HostEvent>): HostEvent {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L)
            val ev = events.poll(remainingMs, TimeUnit.MILLISECONDS)
                ?: throw AssertionError("Timed out waiting for HostEvent")
            if (ev !is HostEvent.Progress && ev !is HostEvent.SyncStarted) return ev
        }
    }

    private fun leaseHead(local: LocalFolderBackend): String? =
        local.readSmall("worlds/$cloudId/lease.json")?.bytes?.let { LeaseJson.fromJson(it).head }

    private fun mutateLevel(worldDir: Path, seed: Int) {
        val level = worldDir.resolve("level.dat")
        Files.write(level, Random(seed).nextBytes(1200))
        Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))
    }

    private fun leaseManager(backend: StorageBackend, who: Holder): LeaseManager =
        LeaseManager(backend, "worlds/$cloudId/lease.json", who, clock = { now })

    private fun acquire(who: LeaseManager): AcquireResult =
        who.tryAcquire(emptyList(), "mods-hash", "1.21.1")

    @Test
    fun `begin offers the lease to bob`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-1"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-1"), seed = 1)
        val cacheDir = tmp.resolve("cache-1")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            session.syncNow()
            val head = assertNotNull(session.committedHead)

            assertTrue(session.beginHandoff(bob))

            val carolMgr = leaseManager(local, carol)
            assertIs<AcquireResult.HeldBy>(acquire(carolMgr))

            val bobMgr = leaseManager(local, bob)
            val acq = assertIs<AcquireResult.Acquired>(acquire(bobMgr))
            assertEquals(head, acq.lease.head)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `successor never answers is cancelled and hosting goes on`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-2"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-2"), seed = 2)
        val cacheDir = tmp.resolve("cache-2")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            assertTrue(session.beginHandoff(bob))
            assertEquals(HostSession.TakeBack.OURS, session.cancelHandoff())

            val bobMgr = leaseManager(local, bob)
            assertIs<AcquireResult.HeldBy>(acquire(bobMgr))

            mutateLevel(worldDir, 22)
            assertIs<HostEvent.Uploaded>(session.syncNow())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `too late to cancel once successor acquired`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-3"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-3"), seed = 3)
        val cacheDir = tmp.resolve("cache-3")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val headBefore = assertNotNull(leaseHead(local))

            assertTrue(session.beginHandoff(bob))
            val bobMgr = leaseManager(local, bob)
            assertIs<AcquireResult.Acquired>(acquire(bobMgr))

            assertEquals(HostSession.TakeBack.THEIRS, session.cancelHandoff())

            mutateLevel(worldDir, 33)
            assertFalse(session.syncNow() is HostEvent.Uploaded)
            assertEquals(headBefore, leaseHead(local))
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `no uploads while handing off`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-4"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-4"), seed = 4)
        val cacheDir = tmp.resolve("cache-4")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            assertTrue(session.beginHandoff(bob))
            val headBefore = assertNotNull(leaseHead(local))

            mutateLevel(worldDir, 44)
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(headBefore, leaseHead(local))
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `handed off ends session without uploading and keeps successor lease`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-5"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-5"), seed = 5)
        val cacheDir = tmp.resolve("cache-5")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head = assertNotNull(session.committedHead)

            assertTrue(session.beginHandoff(bob))
            val bobMgr = leaseManager(local, bob)
            assertIs<AcquireResult.Acquired>(acquire(bobMgr))
            session.confirmHandoff()

            // The old host still writes its last save after handing over.
            mutateLevel(worldDir, 55)
            session.finishHandedOff()

            assertFalse(session.active)
            assertTrue(session.handedOff)
            val stateText = Files.readString(cacheDir.resolve("state.json"), Charsets.UTF_8)
            assertTrue(stateText.contains(head), "state.json should contain committedHead $head but was: $stateText")
            assertTrue(bobMgr.heartbeat())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `both players vanish after the offer and lease expires to the third player`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-6"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-6"), seed = 6)
        val cacheDir = tmp.resolve("cache-6")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head = assertNotNull(session.committedHead)

            assertTrue(session.beginHandoff(bob))
            val carolMgr = leaseManager(local, carol)
            assertIs<AcquireResult.HeldBy>(acquire(carolMgr))

            now += 121_000L
            val acq = assertIs<AcquireResult.Acquired>(acquire(carolMgr))
            assertEquals(head, acq.lease.head)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `host crash while hosting expires the lease to the next player`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-7"), clock = { now })
        val worldDir = createTinyWorld(tmp.resolve("world-7"), seed = 7)
        val cacheDir = tmp.resolve("cache-7")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head = assertNotNull(session.committedHead)

            val bobMgr = leaseManager(local, bob)
            assertIs<AcquireResult.HeldBy>(acquire(bobMgr))

            // The cleanup after the first upload may still renew the lease once.
            var result = acquire(bobMgr)
            for (attempt in 1..5) {
                if (result is AcquireResult.Acquired) break
                Thread.sleep(200)
                now += 121_000L
                result = acquire(bobMgr)
            }
            val acq = assertIs<AcquireResult.Acquired>(result)
            assertEquals(head, acq.lease.head)
            assertEquals(session.committedHead, acq.lease.head)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `waiting for the next host ends when it takes the lease`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-20"), clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-20"), createTinyWorld(tmp.resolve("world-20")), events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertTrue(session.beginHandoff(bob))
            assertFalse(session.awaitHandoffTaken(0))
            assertIs<AcquireResult.Acquired>(acquire(leaseManager(local, bob)))
            assertTrue(session.awaitHandoffTaken(0))
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `a third player with the lease is not the next host`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-21"), clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-21"), createTinyWorld(tmp.resolve("world-21")), events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertTrue(session.beginHandoff(bob))
            now += 200_000 // the offer has expired
            assertIs<AcquireResult.Acquired>(acquire(leaseManager(local, carol)))
            assertEquals(HostSession.TakeBack.LOST, session.cancelHandoff())
            assertFalse(session.active)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `without the cloud the lease is taken again before the next upload`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-22"), clock = { now })
        var down = false
        val flaky = object : StorageBackend by local {
            override fun readSmall(path: String) =
                if (down && path.endsWith("lease.json")) throw java.io.IOException("no network") else local.readSmall(path)
        }
        val worldDir = createTinyWorld(tmp.resolve("world-22"))
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(flaky, tmp.resolve("cache-22"), worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertTrue(session.beginHandoff(bob))
            down = true
            assertEquals(HostSession.TakeBack.OURS, session.cancelHandoff())
            mutateLevel(worldDir, 23)
            assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(session.active)
            down = false
            assertIs<HostEvent.Uploaded>(session.syncNow())
            assertIs<AcquireResult.HeldBy>(acquire(leaseManager(local, bob)))
        } finally {
            session.stop(finalSync = false)
        }
    }
}
