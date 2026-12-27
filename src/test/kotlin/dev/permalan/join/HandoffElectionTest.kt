// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseJson
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.Transport
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HandoffElectionTest {

    @field:TempDir
    lateinit var tempDir: Path

    @Test
    fun `priority hosts are chosen in configured order before random candidates`() {
        val entries = listOf(
            HandoffEntry("id-charlie", "Charlie", t = 1_000L, rnd = Long.MIN_VALUE),
            HandoffEntry("id-bob", "Bob", t = 1_000L, rnd = 500L),
            HandoffEntry("id-alice", "Alice", t = 1_000L, rnd = 999L),
        )
        val chosen = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("Alice", "Bob"),
            excludedNames = emptySet(),
        )
        assertEquals("id-alice", chosen?.id)

        val ordered = HandoffElection.orderCandidates(entries, listOf("Bob", "Alice"))
        assertEquals(listOf("id-bob", "id-alice", "id-charlie"), ordered.map { it.id })
    }

    @Test
    fun `falls back to ascending rnd when no priority hosts match`() {
        val entries = listOf(
            HandoffEntry("id-1", "PlayerA", t = 1_000L, rnd = 42L),
            HandoffEntry("id-2", "PlayerB", t = 1_000L, rnd = -10L),
            HandoffEntry("id-3", "PlayerC", t = 1_000L, rnd = 0L),
        )
        val ordered = HandoffElection.orderCandidates(entries, priorityHosts = listOf("AbsentHost"))
        assertEquals(listOf("id-2", "id-3", "id-1"), ordered.map { it.id })
        assertEquals("id-2", HandoffElection.selectCandidate(entries, listOf("AbsentHost"))?.id)
    }

    @Test
    fun `excluded names are skipped case-insensitively and empty result returns null`() {
        val entries = listOf(
            HandoffEntry("id-alice", "Alice", t = 1_000L, rnd = 100L),
            HandoffEntry("id-bob", "Bob", t = 1_000L, rnd = 50L),
            HandoffEntry("id-charlie", "Charlie", t = 1_000L, rnd = 10L),
        )
        val afterFirstExclude = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("ALICE"),
        )
        assertEquals("id-bob", afterFirstExclude?.id)

        val afterSecondExclude = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("Alice", "bob"),
        )
        assertEquals("id-charlie", afterSecondExclude?.id)

        val noneLeft = HandoffElection.selectCandidate(
            entries = entries,
            priorityHosts = listOf("alice", "bob"),
            excludedNames = setOf("Alice", "Bob", "Charlie"),
        )
        assertNull(noneLeft)
    }

    @Test
    fun `ties on rnd and priority are broken deterministically`() {
        val entries = listOf(
            HandoffEntry("id-2", "Zed", t = 1_000L, rnd = 7L),
            HandoffEntry("id-3", "Amy", t = 1_000L, rnd = 7L),
            HandoffEntry("id-1", "amy", t = 1_000L, rnd = 7L),
        )
        val ordered = HandoffElection.orderCandidates(entries, priorityHosts = emptyList())
        assertEquals(listOf("id-1", "id-3", "id-2"), ordered.map { it.id })
    }

    @Test
    fun `filterFreshEntries keeps entries within 5 minutes and drops older ones`() {
        val now = 1_000_000L
        val entries = listOf(
            HandoffEntry("fresh", "Fresh", t = now - 60_000L, rnd = 1L),
            HandoffEntry("boundary", "Boundary", t = now - HandoffElection.MAX_ENTRY_AGE_MS, rnd = 2L),
            HandoffEntry("stale", "Stale", t = now - HandoffElection.MAX_ENTRY_AGE_MS - 1L, rnd = 3L),
        )
        val kept = HandoffElection.filterFreshEntries(entries, now)
        assertEquals(listOf("fresh", "boundary"), kept.map { it.id })
    }

    @Test
    fun `encode and decode handoff payload roundtrips and rejects invalid json`() {
        val encoded = HandoffElection.encodePayload("Alice", 123456L, -99L)
        val decoded = HandoffElection.decodeEntry("uuid-1", encoded)
        assertNotNull(decoded)
        assertEquals(HandoffEntry("uuid-1", "Alice", 123456L, -99L), decoded)

        assertNull(HandoffElection.decodeEntry("uuid-2", "{bad".toByteArray()))
        assertNull(HandoffElection.decodeEntry("uuid-3", """{"name":"","t":1,"rnd":2}""".toByteArray()))
    }

    @Test
    fun `cleanupExpiredEntries deletes entries older than 10 minutes only`() {
        val now = 2_000_000L
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { now }
        val cloudId = "cloud-1"
        val oldPath = HandoffElection.entryPath(cloudId, "old")
        val freshPath = HandoffElection.entryPath(cloudId, "fresh")
        backend.writeIfMatch(
            oldPath,
            HandoffElection.encodePayload("Old", now - HandoffElection.CLEANUP_MAX_AGE_MS - 1L, 1L),
            null,
        )
        backend.writeIfMatch(
            freshPath,
            HandoffElection.encodePayload("Fresh", now - 60_000L, 2L),
            null,
        )

        HandoffElection.cleanupExpiredEntries(backend, cloudId, now)

        assertNull(backend.readSmall(oldPath))
        assertNotNull(backend.readSmall(freshPath))
    }

    private val leaseNow = 1_000_000L
    private val self = Holder("self-id", "Self")
    private val host = Holder("host-id", "Alice")

    private fun writeHostingLease(
        backend: LocalFolderBackend,
        cloudId: String,
        transports: List<Transport>,
    ) {
        val lease = Lease(
            epoch = 1L,
            head = "worlds/$cloudId/manifests/1.json",
            holder = host,
            state = LeaseState.HOSTING,
            handoffTo = null,
            transports = transports,
            heartbeatMillis = leaseNow,
            modsHash = "mods",
            mcVersion = "1.21.1",
            hostingSinceMillis = leaseNow,
        )
        backend.writeIfMatch("worlds/$cloudId/lease.json", LeaseJson.toJson(lease), null)
    }

    private fun clearOverrides() {
        HandoffElection.pollIntervalOverrideMs = null
        HandoffElection.rejoinFirstDelayOverrideMs = null
        HandoffElection.rejoinRetryOverrideMs = null
        HandoffElection.collectionWindowOverrideMs = null
    }

    @Test
    fun `waits as HostSaving while the old host closes instead of rejoining`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-closing"
        val leasePath = "worlds/$cloudId/lease.json"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        val initial = backend.readSmall(leasePath)!!
        val closing = LeaseJson.fromJson(initial.bytes).copy(
            startPhase = LeaseManager.PHASE_CLOSING,
            startProgress = 40,
        )
        backend.writeIfMatch(leasePath, LeaseJson.toJson(closing), initial.etag)

        val statuses = ArrayList<HandoffStatus>()
        var connects = 0
        var idle = false
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.rejoinFirstDelayOverrideMs = 0L
        HandoffElection.rejoinRetryOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = host.id,
                isCancelled = { idle },
                onStatus = { status ->
                    statuses.add(status)
                    if (
                        status is HandoffStatus.HostSaving &&
                        statuses.count { it is HandoffStatus.HostSaving } >= 3
                    ) {
                        val current = backend.readSmall(leasePath)!!
                        val released = LeaseJson.fromJson(current.bytes).copy(
                            state = LeaseState.IDLE,
                            startPhase = null,
                            startProgress = null,
                        )
                        backend.writeIfMatch(leasePath, LeaseJson.toJson(released), current.etag)
                        idle = true
                    }
                },
                onBecomeHost = { false },
                onConnect = { _, _ ->
                    connects += 1
                    true
                },
            )
            assertEquals(HandoffOutcome.Cancelled, outcome)
            assertEquals(0, connects)
            assertTrue(statuses.count { it is HandoffStatus.HostSaving } >= 3)
            assertTrue(statuses.contains(HandoffStatus.HostSaving("Alice", 40)))
            assertTrue(statuses.none { it is HandoffStatus.Rejoining })
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `rejoins old host still hosting when connect succeeds`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-rejoin-ok"
        val transports = listOf(Transport("lan", "192.168.1.5:25565"))
        writeHostingLease(backend, cloudId, transports)
        val statuses = ArrayList<HandoffStatus>()
        val connects = ArrayList<Pair<String?, JoinDecision.Connect>>()
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.rejoinFirstDelayOverrideMs = 0L
        HandoffElection.rejoinRetryOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = host.id,
                isCancelled = { false },
                onStatus = { statuses.add(it) },
                onBecomeHost = { false },
                onConnect = { hostId, decision ->
                    connects.add(hostId to decision)
                    true
                },
            )
            assertEquals(HandoffOutcome.HandedOff, outcome)
            assertEquals(1, connects.size)
            assertEquals(host.id, connects[0].first)
            assertEquals("Alice", connects[0].second.holderName)
            assertEquals(transports, connects[0].second.transports)
            assertTrue(statuses.contains(HandoffStatus.Rejoining("Alice")))
            assertNull(backend.readSmall(HandoffElection.entryPath(cloudId, self.id)))
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `failed rejoin goes back to waiting release and retries until connect succeeds`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-rejoin-retry"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        val statuses = ArrayList<HandoffStatus>()
        val connects = ArrayList<String?>()
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.rejoinFirstDelayOverrideMs = 0L
        HandoffElection.rejoinRetryOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = host.id,
                isCancelled = { false },
                onStatus = { statuses.add(it) },
                onBecomeHost = { false },
                onConnect = { hostId, _ ->
                    connects.add(hostId)
                    connects.size >= 2
                },
            )
            assertEquals(HandoffOutcome.HandedOff, outcome)
            assertEquals(listOf<String?>(host.id, host.id), connects)
            val rejoinIndices = statuses.indices.filter { statuses[it] is HandoffStatus.Rejoining }
            assertEquals(2, rejoinIndices.size)
            val between = statuses.subList(rejoinIndices[0] + 1, rejoinIndices[1])
            assertTrue(between.contains(HandoffStatus.WaitingRelease("Alice")))
            assertTrue(statuses.contains(HandoffStatus.Rejoining("Alice")))
            assertNull(backend.readSmall(HandoffElection.entryPath(cloudId, self.id)))
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `does not rejoin a hosting old host without transports`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-rejoin-no-transports"
        writeHostingLease(backend, cloudId, emptyList())
        val statuses = ArrayList<HandoffStatus>()
        var connects = 0
        var checks = 0
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.rejoinFirstDelayOverrideMs = 0L
        HandoffElection.rejoinRetryOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = host.id,
                isCancelled = { ++checks >= 3 },
                onStatus = { statuses.add(it) },
                onBecomeHost = { false },
                onConnect = { _, _ ->
                    connects += 1
                    true
                },
            )
            assertEquals(HandoffOutcome.Cancelled, outcome)
            assertEquals(0, connects)
            assertTrue(statuses.none { it is HandoffStatus.Rejoining })
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `rejoinImmediately connects without waiting for the first rejoin delay`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-rejoin-immediate"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        val connected = CountDownLatch(1)
        val outcome = AtomicReference<HandoffOutcome?>(null)
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.rejoinFirstDelayOverrideMs = 60_000L
        HandoffElection.rejoinRetryOverrideMs = 5L
        try {
            val worker = Thread {
                outcome.set(
                    HandoffElection.run(
                        backend = backend,
                        cloudId = cloudId,
                        self = self,
                        oldHolderId = host.id,
                        isCancelled = { false },
                        onStatus = {},
                        onBecomeHost = { false },
                        onConnect = { _, _ ->
                            connected.countDown()
                            true
                        },
                        rejoinImmediately = true,
                    ),
                )
            }
            worker.isDaemon = true
            worker.start()
            assertTrue(
                connected.await(2, TimeUnit.SECONDS),
                "onConnect should run without waiting for the first rejoin delay",
            )
            worker.join(2_000L)
            assertEquals(HandoffOutcome.HandedOff, outcome.get())
            assertNull(backend.readSmall(HandoffElection.entryPath(cloudId, self.id)))
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `a next host that goes again before anybody got in leaves the world to the others`() {
        var now = leaseNow
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { now }
        val cloudId = "cloud-next-gone"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        var connects = 0
        val heads = ArrayList<String?>()
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.collectionWindowOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = "the-one-before",
                isCancelled = { false },
                onStatus = {},
                onBecomeHost = { heads.add(it) },
                onConnect = { _, _ ->
                    if (++connects == 4) now += 121_000L // no sign of life for as long as a lease holds
                    false
                },
            )
            assertEquals(HandoffOutcome.HandedOff, outcome)
            assertEquals(4, connects)
            assertEquals(listOf<String?>("worlds/$cloudId/manifests/1.json"), heads)
            assertNull(backend.readSmall(HandoffElection.entryPath(cloudId, self.id)))
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `the chosen one is waited for until the host before it is certainly gone`() {
        var now = leaseNow
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { now }
        val cloudId = "cloud-chosen-waits"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        val bob = Holder("bob-id", "Bob")
        val settings = dev.permalan.world.WorldSettings(priorityHosts = listOf("Bob"))
        dev.permalan.world.WorldSettingsStore.write(backend, cloudId, settings, null)
        val connects = ArrayList<String?>()
        var polls = 0
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.collectionWindowOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = self,
                oldHolderId = "the-one-before",
                isCancelled = {
                    // Alice, who took the world, is gone for good, and only then Bob can have it.
                    if (connects.size >= 3 && ++polls == 1) now += 121_000L
                    if (polls == 20) LeaseManager(backend, "worlds/$cloudId/lease.json", bob, clock = { now })
                        .claimForStart("mods", "1.21.1")
                    if (polls == 40) LeaseManager(backend, "worlds/$cloudId/lease.json", bob, clock = { now })
                        .tryAcquire(listOf(Transport("lan", "192.168.1.6:25565")), "mods", "1.21.1")
                    false
                },
                onStatus = {},
                onBecomeHost = { error("Bob is the one") },
                onConnect = { hostId, _ ->
                    connects.add(hostId)
                    if (connects.size == 1) backend.writeIfMatch(HandoffElection.entryPath(cloudId, bob.id), HandoffElection.encodePayload("Bob", now, 1L), null)
                    hostId == bob.id
                },
            )
            assertEquals(HandoffOutcome.HandedOff, outcome)
            assertEquals(bob.id, connects.last())
        } finally {
            clearOverrides()
        }
    }

    @Test
    fun `nobody waits for a world that is their own already`() {
        val backend = LocalFolderBackend(tempDir, 10_000_000L) { leaseNow }
        val cloudId = "cloud-own"
        writeHostingLease(backend, cloudId, listOf(Transport("lan", "192.168.1.5:25565")))
        val heads = ArrayList<String?>()
        HandoffElection.pollIntervalOverrideMs = 5L
        HandoffElection.collectionWindowOverrideMs = 5L
        try {
            val outcome = HandoffElection.run(
                backend = backend,
                cloudId = cloudId,
                self = host,
                oldHolderId = host.id,
                isCancelled = { false },
                onStatus = {},
                onBecomeHost = { heads.add(it) },
                onConnect = { _, _ -> error("there is nobody to go to") },
            )
            assertEquals(HandoffOutcome.HandedOff, outcome)
            assertEquals(1, heads.size)
        } finally {
            clearOverrides()
        }
    }
}
