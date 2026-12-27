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
import dev.permalan.testutil.FlakyBackend
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.stream.Collectors
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorldDownloaderFaultTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-dl-fault"
    private val alice = Holder("id-alice", "Alice")

    private fun createTinyWorld(dir: Path, seed: Int = 1, extraFile: String? = "notes.txt"): Path {
        Files.createDirectories(dir.resolve("region"))
        val rng = Random(seed)
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
        if (extraFile != null) {
            dir.resolve(extraFile).writeText("extra-$seed")
        }
        val chunks = listOf(ChunkEntry(0, 12345 + seed, 2, false, rng.nextBytes(256)))
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: StorageBackend,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
    ): HostSession {
        val now = 1_000_000L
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

    private fun assertDirectoriesEqualByteForByte(expected: Path, actual: Path) {
        fun filesOf(dir: Path): List<String> = Files.walk(dir).use { s ->
            s.filter { Files.isRegularFile(it) }
                .map { dir.relativize(it).toString().replace('\\', '/') }
                .sorted()
                .collect(Collectors.toList())
        }
        val expectedFiles = filesOf(expected)
        assertEquals(expectedFiles, filesOf(actual))
        for (rel in expectedFiles) {
            assertContentEquals(Files.readAllBytes(expected.resolve(rel)), Files.readAllBytes(actual.resolve(rel)), "Mismatch for $rel")
        }
    }

    private data class CloudWorld(
        val local: LocalFolderBackend,
        val backend: FlakyBackend,
        val hostWorld: Path,
        val head: String,
    )
    private fun uploadCloudWorld(prefix: String): CloudWorld {
        val hostWorld = createTinyWorld(tmp.resolve("$prefix-host-world"), seed = 1, extraFile = "notes.txt")
        val local = LocalFolderBackend(tmp.resolve("$prefix-cloud"), clock = { 1_000_000L })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("$prefix-host-cache"), hostWorld, events)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            val head = assertNotNull(LeaseJson.fromJson(local.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
            return CloudWorld(local, FlakyBackend(local), hostWorld, head)
        } finally {
            session.stop(finalSync = false)
        }
    }

    private fun existingTarget(prefix: String): Path {
        val targetDir = tmp.resolve("$prefix/saves/downloaded-world")
        Files.createDirectories(targetDir)
        targetDir.resolve("keep.txt").writeText("precious")
        return targetDir
    }

    private fun assertTargetUntouched(targetDir: Path) {
        val files = Files.walk(targetDir).use { s ->
            s.filter { Files.isRegularFile(it) }
                .map { targetDir.relativize(it).toString().replace('\\', '/') }
                .sorted()
                .collect(Collectors.toList())
        }
        assertEquals(listOf("keep.txt"), files)
        assertEquals("precious", targetDir.resolve("keep.txt").readText())
        val siblings = Files.list(targetDir.parent).use { s -> s.map { it.fileName.toString() }.sorted().collect(Collectors.toList()) }
        assertEquals(listOf("downloaded-world"), siblings)
    }

    @Test
    fun `pack download failure midway leaves target untouched`() {
        val cloud = uploadCloudWorld("throw")
        val backend = cloud.backend
        backend.failNthCall(FlakyBackend.Op.DOWNLOAD, 1)
        val targetDir = existingTarget("throw")
        val joinerCache = tmp.resolve("throw-joiner-cache")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        assertThrows<Exception> { downloader.download(cloud.head, targetDir) { _, _ -> } }
        assertTrue(backend.counter(FlakyBackend.Op.DOWNLOAD) >= 1)
        assertTargetUntouched(targetDir)
        assertFalse(Files.exists(joinerCache.resolve("state.json")))
    }

    @Test
    fun `truncated pack download is rejected and keeps previous world`() {
        val cloud = uploadCloudWorld("truncate")
        val backend = cloud.backend
        backend.truncateDownloads = { it.contains("/packs/") }
        val targetDir = existingTarget("truncate")
        val joinerCache = tmp.resolve("truncate-joiner-cache")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        assertThrows<Exception> { downloader.download(cloud.head, targetDir) { _, _ -> } }
        assertTrue(backend.counter(FlakyBackend.Op.DOWNLOAD) >= 1)
        assertTargetUntouched(targetDir)
        assertFalse(Files.exists(joinerCache.resolve("state.json")))
    }

    @Test
    fun `corrupted pack download is rejected and keeps previous world`() {
        val cloud = uploadCloudWorld("corrupt")
        val backend = cloud.backend
        backend.corruptDownloads = { it.contains("/packs/") }
        val targetDir = existingTarget("corrupt")
        val joinerCache = tmp.resolve("corrupt-joiner-cache")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        assertThrows<Exception> { downloader.download(cloud.head, targetDir) { _, _ -> } }
        assertTrue(backend.counter(FlakyBackend.Op.DOWNLOAD) >= 1)
        assertTargetUntouched(targetDir)
        assertFalse(Files.exists(joinerCache.resolve("state.json")))
    }

    @Test
    fun `second attempt after corrupt pack failure succeeds byte for byte`() {
        val cloud = uploadCloudWorld("recover")
        val backend = cloud.backend
        val targetDir = existingTarget("recover")
        val joinerCache = tmp.resolve("recover-joiner-cache")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        backend.corruptDownloads = { it.contains("/packs/") }
        assertThrows<Exception> { downloader.download(cloud.head, targetDir) { _, _ -> } }
        assertTargetUntouched(targetDir)

        backend.corruptDownloads = { false }
        downloader.download(cloud.head, targetDir) { _, _ -> }
        assertDirectoriesEqualByteForByte(cloud.hostWorld, targetDir)
    }
}
