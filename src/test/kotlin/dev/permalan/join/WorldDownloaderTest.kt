// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.host.HostEvent
import dev.permalan.host.HostSession
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorldDownloaderTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-dl-test"
    private val alice = Holder("id-alice", "Alice")

    private fun createTinyWorld(dir: Path, seed: Int = 7, extraFile: String? = null): Path {
        Files.createDirectories(dir.resolve("region"))
        val rng = Random(seed)
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
        if (extraFile != null) {
            Files.writeString(dir.resolve(extraFile), "extra-$seed", Charsets.UTF_8)
        }
        val chunks = listOf(
            ChunkEntry(
                index = 0,
                timestamp = 12345 + seed,
                compressionType = 2,
                external = false,
                payload = rng.nextBytes(256),
            ),
        )
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: LocalFolderBackend,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
        clock: () -> Long,
    ): HostSession = HostSession(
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
        leaseClock = clock,
    )

    private fun awaitNonProgressEvent(events: LinkedBlockingQueue<HostEvent>): HostEvent {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L)
            val ev = events.poll(remainingMs, TimeUnit.MILLISECONDS)
                ?: throw AssertionError("Timed out waiting for HostEvent")
            if (ev !is HostEvent.Progress && ev !is HostEvent.SyncStarted) return ev
        }
    }

    private fun assertDirectoriesEqualByteForByte(expected: Path, actual: Path) {
        val expectedFiles = Files.walk(expected).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { expected.relativize(it).toString().replace('\\', '/') }
                .sorted()
                .toList()
        }
        val actualFiles = Files.walk(actual).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { actual.relativize(it).toString().replace('\\', '/') }
                .sorted()
                .toList()
        }
        assertEquals(expectedFiles, actualFiles)
        for (rel in expectedFiles) {
            assertContentEquals(
                Files.readAllBytes(expected.resolve(rel)),
                Files.readAllBytes(actual.resolve(rel)),
                "Mismatch for $rel",
            )
        }
    }

    @Test
    fun `downloads world byte for byte, replaces existing dir on second download, writes state json`() {
        val cloudDir = tmp.resolve("cloud")
        val hostWorld = createTinyWorld(tmp.resolve("host-world"), seed = 1, extraFile = "notes.txt")
        val hostCache = tmp.resolve("host-cache")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })

        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, hostCache, hostWorld, events) { now }
        val head1: String
        val head2: String
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            head1 = assertNotNull(LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)

            // Mutate world (remove notes.txt, add new file, update region) and upload generation 2
            Files.deleteIfExists(hostWorld.resolve("notes.txt"))
            createTinyWorld(hostWorld, seed = 2, extraFile = "v2.txt")
            assertIs<HostEvent.Uploaded>(session.syncNow())
            head2 = assertNotNull(LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
        } finally {
            session.stop(finalSync = false)
        }

        val joinerCache = tmp.resolve("joiner-cache")
        val targetDir = tmp.resolve("saves/downloaded-world")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)

        // First download of head1 into a new directory
        val hostWorldGen1 = createTinyWorld(tmp.resolve("expected-gen1"), seed = 1, extraFile = "notes.txt")
        val progress1 = ArrayList<Pair<Long, Long>>()
        downloader.download(head1, targetDir) { done, total -> progress1.add(done to total) }

        assertDirectoriesEqualByteForByte(hostWorldGen1, targetDir)
        assertTrue(progress1.isNotEmpty())
        val lastProgress1 = progress1.last()
        assertTrue(lastProgress1.second > 0L)
        assertEquals(lastProgress1.second, lastProgress1.first)

        val stateJson1 = Files.readString(joinerCache.resolve("state.json"), Charsets.UTF_8)
        assertEquals("""{"lastHead":"$head1"}""", stateJson1)

        // The far terrain this player has as the host outlives the world it is in
        Files.write(Files.createDirectories(targetDir.resolve("data")).resolve("DistantHorizons.sqlite"), byteArrayOf(1, 2, 3))

        // Second download of head2 into the existing targetDir replaces it cleanly
        val progress2 = ArrayList<Pair<Long, Long>>()
        downloader.download(head2, targetDir) { done, total -> progress2.add(done to total) }

        assertDirectoriesEqualByteForByte(hostWorld, targetDir)
        assertFalse(Files.exists(targetDir.resolve("notes.txt")))
        assertTrue(Files.exists(targetDir.resolve("v2.txt")))
        val terrain = Files.walk(joinerCache.resolve("lod")).use { all -> all.filter { Files.isRegularFile(it) }.toArray().single() as Path }
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(Files.readAllBytes(terrain)))
        val lastProgress2 = progress2.last()
        assertEquals(lastProgress2.second, lastProgress2.first)

        val stateJson2 = Files.readString(joinerCache.resolve("state.json"), Charsets.UTF_8)
        assertEquals("""{"lastHead":"$head2"}""", stateJson2)
    }

    @Test
    fun `corrupt cached pack is detected, re-downloaded and download still succeeds`() {
        val cloudDir = tmp.resolve("cloud")
        val hostWorld = createTinyWorld(tmp.resolve("host-world"), seed = 3)
        val hostCache = tmp.resolve("host-cache")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })

        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, hostCache, hostWorld, events) { now }
        val head: String
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            head = assertNotNull(LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
        } finally {
            session.stop(finalSync = false)
        }

        val joinerCache = tmp.resolve("joiner-cache")
        val targetDir = tmp.resolve("saves/downloaded-world")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        downloader.download(head, targetDir) { _, _ -> }
        assertDirectoriesEqualByteForByte(hostWorld, targetDir)

        // Corrupt one cached pack in place, keeping its size, so the size check still passes.
        val pack = Files.list(joinerCache.resolve("packs")).use { stream ->
            stream.filter { Files.isRegularFile(it) }.findFirst().orElseThrow()
        }
        val packBytes = Files.readAllBytes(pack)
        val corruptedIndex = packBytes.size / 2
        packBytes[corruptedIndex] = (packBytes[corruptedIndex] + 1).toByte()
        Files.write(pack, packBytes)

        // Second download recovers: the corrupt pack is re-fetched and the result is intact.
        val targetDir2 = tmp.resolve("saves/downloaded-world-2")
        downloader.download(head, targetDir2) { _, _ -> }
        assertDirectoriesEqualByteForByte(hostWorld, targetDir2)

        // If the re-download is also corrupt (cloud copy corrupted too), the download fails with
        // a clear IOException and the previous world is left untouched.
        val cloudPack = Files.createTempFile(tmp, "cloud-pack-", ".pack")
        backend.download("worlds/$cloudId/packs/${pack.fileName}", cloudPack)
        val cloudBytes = Files.readAllBytes(cloudPack)
        val cloudIndex = cloudBytes.size / 2
        cloudBytes[cloudIndex] = (cloudBytes[cloudIndex] + 1).toByte()
        Files.write(cloudPack, cloudBytes)
        backend.upload("worlds/$cloudId/packs/${pack.fileName}", cloudPack)
        packBytes[corruptedIndex] = (packBytes[corruptedIndex] + 1).toByte()
        Files.write(pack, packBytes)

        val targetDir3 = tmp.resolve("saves/downloaded-world-3")
        assertThrows<IOException> {
            downloader.download(head, targetDir3) { _, _ -> }
        }
        assertFalse(Files.exists(targetDir3))
        assertDirectoriesEqualByteForByte(hostWorld, targetDir2)
    }

    /** Delegates to [delegate] but reports three byte deltas (3/4 of each pack) while downloading. */
    private class DeltaBackend(private val delegate: LocalFolderBackend) : StorageBackend by delegate {
        val reportedDeltas = AtomicInteger()
        val completedDownloads = AtomicInteger()

        override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
            delegate.download(path, target)
            val chunk = Files.size(target) / 4
            repeat(3) {
                onBytes(chunk)
                reportedDeltas.incrementAndGet()
            }
            completedDownloads.incrementAndGet()
        }
    }

    @Test
    fun `download reports byte deltas before a pack completes and ends at totalBytes`() {
        val cloudDir = tmp.resolve("cloud")
        val hostWorld = createTinyWorld(tmp.resolve("host-world"), seed = 5)
        val hostCache = tmp.resolve("host-cache")
        val now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })

        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, hostCache, hostWorld, events) { now }
        val head: String
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            head = assertNotNull(LeaseJson.fromJson(local.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
        } finally {
            session.stop(finalSync = false)
        }

        val fake = DeltaBackend(local)
        val joinerCache = tmp.resolve("joiner-cache")
        val targetDir = tmp.resolve("saves/downloaded-world")
        val downloader = WorldDownloader(fake, cloudId, joinerCache)

        val progress = ArrayList<Pair<Long, Long>>()
        val completedWhenReported = ArrayList<Int>()
        downloader.download(head, targetDir) { done, total ->
            progress.add(done to total)
            completedWhenReported.add(fake.completedDownloads.get())
        }

        assertDirectoriesEqualByteForByte(hostWorld, targetDir)
        val last = progress.last()
        assertEquals(last.second, last.first)
        assertTrue(last.second > 0L)
        val deltaCount = fake.reportedDeltas.get()
        assertTrue(deltaCount >= 3 && deltaCount % 3 == 0, "fake reports three deltas per pack, got $deltaCount")

        // Deltas are reported as increasing values while no pack has completed yet...
        val beforeCompletion = progress.indices.filter {
            completedWhenReported[it] == 0 && progress[it].first > 0L
        }
        assertTrue(beforeCompletion.size >= 3, "expected at least three byte-level updates before a pack completes: $progress")
        for (i in 1 until beforeCompletion.size) {
            assertTrue(
                progress[beforeCompletion[i]].first > progress[beforeCompletion[i - 1]].first,
                "streamed progress must increase: $progress",
            )
        }
        assertTrue(progress[beforeCompletion.last()].first < last.second, "streamed progress must stay below the total")
        // ...and progress never goes backwards, ending exactly at totalBytes.
        for (i in 1 until progress.size) {
            assertTrue(progress[i].first >= progress[i - 1].first, "progress must never go back: $progress")
        }
        assertEquals(last.second, last.first)
    }

    @Test
    fun `a big pack comes in several parts at once, and a part that fails leaves nothing behind`() {
        val hostWorld = createTinyWorld(tmp.resolve("host-world"), seed = 6)
        // Cannot be compressed: a single blob, and so a pack of its own.
        Files.write(hostWorld.resolve("map.dat"), Random(8).nextBytes((27 shl 20) + 123))
        val now = 1_000_000L
        val local = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("host-cache"), hostWorld, events) { now }
        val head: String
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            head = assertNotNull(LeaseJson.fromJson(local.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
        } finally {
            session.stop(finalSync = false)
        }

        val reads = AtomicInteger()
        val failing = AtomicInteger(3)
        val parts = object : StorageBackend by local {
            override val readsParts get() = true
            override val downloadParallelism get() = 3
            override fun readRange(path: String, offset: Long, length: Int): ByteArray {
                if (reads.incrementAndGet() == failing.get()) throw IOException("cut")
                return local.readRange(path, offset, length)
            }
        }
        val cache = tmp.resolve("joiner-cache")
        val target = tmp.resolve("saves/downloaded-world")
        assertThrows<IOException> { WorldDownloader(parts, cloudId, cache).download(head, target) { _, _ -> } }
        assertFalse(Files.exists(target))
        assertTrue(Files.list(cache.resolve("packs")).use { s -> s.noneMatch { it.fileName.toString().startsWith(".tmp") } })

        failing.set(-1)
        reads.set(0)
        val progress = ArrayList<Long>()
        var total = 0L
        WorldDownloader(parts, cloudId, cache).download(head, target) { done, all -> progress.add(done); total = all }
        assertEquals(4, reads.get())
        assertEquals(progress.sorted(), progress)
        assertEquals(total, progress.last())
        assertDirectoriesEqualByteForByte(hostWorld, target)
    }

    @Test
    fun `failure leaves existing targetDir untouched`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)
        val joinerCache = tmp.resolve("joiner-cache")
        val targetDir = tmp.resolve("saves/existing")
        Files.createDirectories(targetDir)
        val sentinel = targetDir.resolve("keep.txt")
        Files.writeString(sentinel, "precious", Charsets.UTF_8)

        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        assertThrows<IllegalStateException> {
            downloader.download("worlds/$cloudId/manifests/999.json", targetDir) { _, _ -> }
        }

        assertTrue(Files.exists(sentinel))
        assertEquals("precious", Files.readString(sentinel, Charsets.UTF_8))
        assertFalse(Files.exists(joinerCache.resolve("state.json")))
    }
}
