// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import dev.permalan.testutil.FlakyBackend
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HostSessionFaultTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-fault"
    private val alice = Holder("id-alice", "Alice")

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
        self: Holder = alice,
    ): HostSession {
        val now = 1_000_000L
        return HostSession(
            backend = backend,
            cloudId = cloudId,
            self = self,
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

    private fun assertDirectoriesEqualByteForByte(expected: Path, actual: Path) {
        fun filesOf(dir: Path): List<String> = Files.walk(dir).use { s ->
            s.filter { Files.isRegularFile(it) }
                .map { dir.relativize(it).toString().replace('\\', '/') }
                .sorted()
                .toList()
        }
        val expectedFiles = filesOf(expected)
        assertEquals(expectedFiles, filesOf(actual))
        for (rel in expectedFiles) {
            assertContentEquals(Files.readAllBytes(expected.resolve(rel)), Files.readAllBytes(actual.resolve(rel)), "Mismatch for $rel")
        }
    }

    @Test
    fun `pack upload failure keeps head and next sync uploads complete world`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-a"), clock = { 1_000_000L })
        val backend = FlakyBackend(local)
        val worldDir = createTinyWorld(tmp.resolve("world-a"), seed = 1, extraFile = null)
        val cacheDir = tmp.resolve("cache-a")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events)
        val head1: String
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            head1 = assertNotNull(leaseHead(local))
            assertEquals("worlds/$cloudId/manifests/1.json", head1)

            mutateLevel(worldDir, 99)
            backend.failUploadsMatching = { it.startsWith("worlds/$cloudId/packs/") }
            assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(backend.counter(FlakyBackend.Op.UPLOAD) >= 1)
            assertEquals(head1, leaseHead(local))
            assertEquals(
                setOf("1.json"),
                local.list("worlds/$cloudId/manifests/").map { it.path.substringAfterLast('/') }.toSet(),
            )

            backend.failUploadsMatching = { false }
            assertEquals(2L, assertIs<HostEvent.Uploaded>(session.syncNow()).generation)
            assertEquals("worlds/$cloudId/manifests/2.json", leaseHead(local))
        } finally {
            session.stop(finalSync = false)
        }

        val downloader = WorldDownloader(backend, cloudId, tmp.resolve("joiner-cache-a"))
        val targetDir = tmp.resolve("saves/world-a")
        val head = assertNotNull(leaseHead(local))
        downloader.download(head, targetDir) { _, _ -> }
        assertDirectoriesEqualByteForByte(worldDir, targetDir)
    }

    @Test
    fun `manifest write failure keeps head and next sync succeeds`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-b"), clock = { 1_000_000L })
        val backend = FlakyBackend(local)
        val worldDir = createTinyWorld(tmp.resolve("world-b"), seed = 2)
        val cacheDir = tmp.resolve("cache-b")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head1 = assertNotNull(leaseHead(local))

            mutateLevel(worldDir, 98)
            backend.failWriteIfMatchMatching = { it.startsWith("worlds/$cloudId/manifests/") }
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(head1, leaseHead(local))
            assertEquals(
                setOf("1.json"),
                local.list("worlds/$cloudId/manifests/").map { it.path.substringAfterLast('/') }.toSet(),
            )

            backend.failWriteIfMatchMatching = { false }
            assertEquals(2L, assertIs<HostEvent.Uploaded>(session.syncNow()).generation)
            assertEquals("worlds/$cloudId/manifests/2.json", leaseHead(local))
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `a host that comes back in the middle of an upload does not touch what the next one has uploaded`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-e"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-e"), seed = 5)
        val bobsWorld = tmp.resolve("saves/bob-e")
        val bob = Holder("id-bob", "Bob")
        val bobsEvents = LinkedBlockingQueue<HostEvent>()
        var bobs: HostSession? = null
        // Alice's computer stands still right before her second copy goes up. Bob takes over and uploads his.
        val slow = object : StorageBackend by local {
            override fun upload(path: String, file: Path, onProgress: (Long) -> Unit) {
                if (bobs == null && path.startsWith("worlds/$cloudId/packs/2-")) {
                    val head = assertNotNull(leaseHead(local))
                    WorldDownloader(local, cloudId, tmp.resolve("cache-bob")).download(head, bobsWorld) { _, _ -> }
                    val lease = LeaseManager(local, "worlds/$cloudId/lease.json", bob, clock = { 1_000_000L })
                    assertIs<AcquireResult.Acquired>(lease.takeOver((lease.status() as LeaseStatus.Alive).lease, emptyList(), "mods-hash", "1.21.1"))
                    mutateLevel(bobsWorld, 7)
                    val session = newSession(local, tmp.resolve("cache-bob"), bobsWorld, bobsEvents, bob).also { bobs = it }
                    assertTrue(session.start())
                    assertEquals(2L, assertIs<HostEvent.Uploaded>(session.syncNow()).generation)
                }
                local.upload(path, file, onProgress)
            }
        }
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(slow, tmp.resolve("cache-e"), worldDir, events)
        try {
            assertTrue(session.start())
            session.syncNow()
            mutateLevel(worldDir, 6)
            session.syncNow() // or the session's own upload, if that one comes first
            assertTrue(events.any { it is HostEvent.LeaseLost }, "$events")
            assertEquals("worlds/$cloudId/manifests/2.json", leaseHead(local))
            assertEquals(1, local.list("worlds/$cloudId/manifests/").count { it.path.endsWith("/2.json") })
        } finally {
            session.stop(finalSync = false)
            bobs?.stop(finalSync = false)
        }
        val again = tmp.resolve("saves/again-e")
        WorldDownloader(local, cloudId, tmp.resolve("cache-carol")).download(assertNotNull(leaseHead(local)), again) { _, _ -> }
        assertDirectoriesEqualByteForByte(bobsWorld, again)
    }

    @Test
    fun `final sync retry skips the packs the failed attempt already uploaded`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-d"), clock = { 1_000_000L })
        val backend = FlakyBackend(local)
        val worldDir = createTinyWorld(tmp.resolve("world-d"), seed = 4)
        val cacheDir = tmp.resolve("cache-d")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertEquals("worlds/$cloudId/manifests/1.json", assertNotNull(leaseHead(local)))

            var failedManifest = false
            var uploadsAtFailure = -1
            backend.failWriteIfMatchMatching = { path ->
                if (path == "worlds/$cloudId/manifests/2.json" && !failedManifest) {
                    failedManifest = true
                    uploadsAtFailure = backend.counter(FlakyBackend.Op.UPLOAD)
                    true
                } else {
                    false
                }
            }
            val uploadsAfterFirstUpload = backend.counter(FlakyBackend.Op.UPLOAD)
            mutateLevel(worldDir, 96)

            // The first attempt uploads the new snapshot and fails writing the manifest; the retry
            // (after 3 s) finds every pack in the cloud and must not upload any of them again.
            session.stop(finalSync = true, finalTimeoutMillis = 30_000)

            assertTrue(failedManifest, "the manifest write should have failed once")
            assertTrue(uploadsAtFailure > uploadsAfterFirstUpload, "the first attempt should upload the new packs")
            assertEquals(uploadsAtFailure, backend.counter(FlakyBackend.Op.UPLOAD), "the retry re-uploaded packs")
            assertEquals("worlds/$cloudId/manifests/2.json", leaseHead(local))
            val results = generateSequence { events.poll() }.filter { it !is HostEvent.Progress && it !is HostEvent.SyncStarted }.toList()
            assertTrue(results.any { it is HostEvent.Error }, "the failed attempt should report its error: $results")
            val uploaded = assertIs<HostEvent.Uploaded>(results.last())
            assertEquals(2L, uploaded.generation)
            assertTrue(results.dropLast(1).none { it is HostEvent.Uploaded }, "only the committed generation is uploaded: $results")
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `commitHead failure keeps head and local state, next sync succeeds`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-c"), clock = { 1_000_000L })
        val backend = FlakyBackend(local)
        val worldDir = createTinyWorld(tmp.resolve("world-c"), seed = 3)
        val cacheDir = tmp.resolve("cache-c")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head1 = assertNotNull(leaseHead(local))

            var failLease = true
            backend.failWriteIfMatchMatching = { it == "worlds/$cloudId/lease.json" && failLease }
            mutateLevel(worldDir, 97)
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(head1, leaseHead(local))
            val state1 = Files.readString(cacheDir.resolve("state.json"))
            assertTrue(state1.contains(head1))

            failLease = false
            val uploaded = assertIs<HostEvent.Uploaded>(session.syncNow())
            assertEquals(3L, uploaded.generation)
            val head3 = "worlds/$cloudId/manifests/3.json"
            assertEquals(head3, leaseHead(local))
            assertTrue(Files.readString(cacheDir.resolve("state.json")).contains(head3))
        } finally {
            session.stop(finalSync = false)
        }
    }
}
