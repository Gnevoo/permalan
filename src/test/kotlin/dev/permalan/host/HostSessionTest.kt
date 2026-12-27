// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.client.ExitSync
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.PackCache
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HostSessionTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-1"
    private val alice = Holder("id-alice", "Alice")
    private val bob = Holder("id-bob", "Bob")

    private fun createTinyWorld(dir: Path, rng: Random = Random(42)): Path {
        Files.createDirectories(dir.resolve("region"))
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
        val chunks = listOf(
            ChunkEntry(
                index = 0,
                timestamp = 12345,
                compressionType = 2,
                external = false,
                payload = rng.nextBytes(256),
            ),
            ChunkEntry(
                index = 1,
                timestamp = 12346,
                compressionType = 2,
                external = false,
                payload = rng.nextBytes(512),
            ),
        )
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: StorageBackend,
        holder: Holder,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
        uploadIntervalMillis: Long = 3_600_000L,
        clock: (() -> Long)? = null,
    ): HostSession = HostSession(
        backend = backend,
        cloudId = cloudId,
        self = holder,
        modsHash = "mods-abc",
        mcVersion = "1.21.1",
        cacheDir = cacheDir,
        prepareStaging = { staging, _ -> StagingMirror.mirror(worldDir, staging) },
        events = { events.add(it) },
        uploadIntervalMillis = uploadIntervalMillis,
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

    @Test
    fun `full host session lifecycle`() {
        val cloudDir = tmp.resolve("cloud")
        val worldDir = createTinyWorld(tmp.resolve("world"))
        val cache1 = tmp.resolve("cache1")
        val cache2 = tmp.resolve("cache2")
        val cacheFresh = tmp.resolve("cacheFresh")
        var now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })

        val events1 = LinkedBlockingQueue<HostEvent>()
        val s1 = newSession(backend, alice, cache1, worldDir, events1) { now }
        try {
            assertTrue(s1.start())
            assertTrue(s1.active)

            val initial = awaitNonProgressEvent(events1)
            val uploaded1 = assertIs<HostEvent.Uploaded>(initial)
            assertEquals(1L, uploaded1.generation)
            assertEquals(2, uploaded1.chunksChanged)

            val expectedHead1 = "worlds/$cloudId/manifests/1.json"
            val leaseBytes = backend.readSmall("worlds/$cloudId/lease.json")?.bytes
            assertNotNull(leaseBytes)
            assertEquals(expectedHead1, LeaseJson.fromJson(leaseBytes).head)

            val stateJson1 = Files.readString(cache1.resolve("state.json"))
            assertTrue(stateJson1.contains(expectedHead1), "state.json was: $stateJson1")

            // syncNow without changes -> NothingChanged
            val noChange = s1.syncNow()
            assertIs<HostEvent.NothingChanged>(noChange)
            assertIs<HostEvent.NothingChanged>(awaitNonProgressEvent(events1))

            // Change level.dat -> Uploaded(generation 2)
            val level = worldDir.resolve("level.dat")
            Files.write(level, Random(99).nextBytes(1200))
            Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))

            val sync2 = s1.syncNow()
            val uploaded2 = assertIs<HostEvent.Uploaded>(sync2)
            assertEquals(2L, uploaded2.generation)
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events1))
            assertEquals("worlds/$cloudId/manifests/2.json", LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)

            // Second HostSession (other Holder, other cacheDir) start -> false with HeldByOther
            val events2 = LinkedBlockingQueue<HostEvent>()
            val s2 = newSession(backend, bob, cache2, worldDir, events2) { now }
            assertFalse(s2.start())
            assertFalse(s2.active)
            val held = assertIs<HostEvent.HeldByOther>(awaitNonProgressEvent(events2))
            assertEquals("Alice", held.holderName)
        } finally {
            s1.stop(finalSync = false)
        }
        assertFalse(s1.active)

        // New session with a fresh cacheDir (lastHead null) -> start false with RemoteIsNewer
        val eventsFresh = LinkedBlockingQueue<HostEvent>()
        val sFresh = newSession(backend, bob, cacheFresh, worldDir, eventsFresh) { now }
        assertFalse(sFresh.start())
        assertFalse(sFresh.active)
        assertIs<HostEvent.RemoteIsNewer>(awaitNonProgressEvent(eventsFresh))

        // Deleted from the cloud: not even the computer that has all of it uploads it again
        val owner = dev.permalan.lease.LeaseManager(backend, "worlds/$cloudId/lease.json", alice, clock = { now })
        assertIs<dev.permalan.lease.AcquireResult.Acquired>(owner.claimForStart("mods", "1.21.1"))
        assertTrue(owner.commitHead(dev.permalan.world.StopPermanence.deletedHead(cloudId)))
        assertTrue(owner.release())
        val eventsGone = LinkedBlockingQueue<HostEvent>()
        assertFalse(newSession(backend, alice, cache1, worldDir, eventsGone) { now }.start())
        assertIs<HostEvent.Deleted>(awaitNonProgressEvent(eventsGone))

        // Session with first cacheDir -> start true
        val eventsReopen = LinkedBlockingQueue<HostEvent>()
        val sReopen = newSession(backend, alice, cache1, worldDir, eventsReopen) { now }
        try {
            assertTrue(sReopen.start())
            assertTrue(sReopen.active)
            // Already in the cloud: no upload on entry, the first one waits for the normal interval.
            assertNotNull(sReopen.nextSyncInMillis())
            assertNull(eventsReopen.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS))
        } finally {
            sReopen.stop(finalSync = false)
        }
    }

    @Test
    fun `the first copy of a session does not read again what has not changed since the last one`() {
        val worldDir = createTinyWorld(tmp.resolve("world-known"))
        val cacheDir = tmp.resolve("cache-known")
        val now = 1_000_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud-known"), clock = { now })
        var first = true
        fun session(check: (HostEvent) -> Unit) {
            val events = LinkedBlockingQueue<HostEvent>()
            val s = newSession(backend, alice, cacheDir, worldDir, events) { now }
            try {
                assertTrue(s.start())
                check(if (first) awaitNonProgressEvent(events) else s.syncNow())
                first = false
            } finally {
                s.stop(finalSync = false)
            }
        }
        session { assertEquals(1L, assertIs<HostEvent.Uploaded>(it).generation) }

        // Not something that happens; it tells whether the file is read.
        val copy = cacheDir.resolve("staging/level.dat")
        val time = Files.getLastModifiedTime(copy)
        Files.write(copy, ByteArray(1024))
        Files.setLastModifiedTime(copy, time)
        session { assertIs<HostEvent.NothingChanged>(it) }

        Files.write(worldDir.resolve("level.dat"), ByteArray(1030))
        session { assertEquals(2L, assertIs<HostEvent.Uploaded>(it).generation) }

        // A list that belongs to another copy, or that cannot be read, is not used.
        Files.write(copy, ByteArray(1030) { 1 })
        Files.setLastModifiedTime(copy, Files.getLastModifiedTime(worldDir.resolve("level.dat")))
        val list = cacheDir.resolve("stamps.json")
        Files.writeString(list, Files.readString(list).replace("manifests/2.json", "manifests/1.json"))
        session { assertEquals(3L, assertIs<HostEvent.Uploaded>(it).generation) }
        Files.writeString(list, "{broken")
        session { assertIs<HostEvent.NothingChanged>(it) }
    }

    @Test
    fun `skips orphan manifests above the head`() {
        val cloudDir = tmp.resolve("cloud-orphan")
        val worldDir = createTinyWorld(tmp.resolve("world-orphan"))
        val cacheDir = tmp.resolve("cache-orphan")
        var now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })

        val events1 = LinkedBlockingQueue<HostEvent>()
        val s1 = newSession(backend, alice, cacheDir, worldDir, events1) { now }
        try {
            assertTrue(s1.start())
            val uploaded1 = assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events1))
            assertEquals(1L, uploaded1.generation)
        } finally {
            s1.stop(finalSync = false)
        }

        val orphan = assertIs<CasResult.Ok>(
            backend.writeIfMatch(
                "worlds/$cloudId/manifests/2.json",
                "orphan".toByteArray(Charsets.UTF_8),
                null,
            ),
        )

        val events2 = LinkedBlockingQueue<HostEvent>()
        val s2 = newSession(backend, alice, cacheDir, worldDir, events2) { now }
        try {
            assertTrue(s2.start())
            assertTrue(s2.active)

            val level = worldDir.resolve("level.dat")
            Files.write(level, Random(123).nextBytes(1300))
            Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))

            val uploaded3 = assertIs<HostEvent.Uploaded>(s2.syncNow())
            assertEquals(3L, uploaded3.generation)
            val expectedHead3 = "worlds/$cloudId/manifests/3.json"
            assertEquals(expectedHead3, LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
            val stateJson = Files.readString(cacheDir.resolve("state.json"))
            assertTrue(stateJson.contains(expectedHead3), "state.json was: $stateJson")
        } finally {
            s2.stop(finalSync = false)
        }
    }

    /** Fails the next pack upload once, simulating a transient cloud error during the final sync. */
    private class UploadFailOnceBackend(
        private val delegate: StorageBackend,
    ) : StorageBackend by delegate {
        val failNextPackUpload = AtomicBoolean(false)

        override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
            if (path.contains("/packs/") && failNextPackUpload.compareAndSet(true, false)) {
                throw IOException("simulated transient upload failure")
            }
            delegate.upload(path, file, progress)
        }
    }

    /** Reports one pack with a wrong size on the next packs listing, and counts uploads per path. */
    private class WrongSizeListOnceBackend(
        private val delegate: StorageBackend,
        private val packsPrefix: String,
    ) : StorageBackend by delegate {
        val tamperNextPackList = AtomicBoolean(false)
        val uploads = ConcurrentHashMap<String, AtomicInteger>()
        @Volatile
        var tamperedPath: String? = null

        override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
            uploads.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            delegate.upload(path, file, progress)
        }

        override fun list(prefix: String): List<RemoteFile> {
            val files = delegate.list(prefix)
            if (prefix == packsPrefix && files.isNotEmpty() && tamperNextPackList.compareAndSet(true, false)) {
                // Pick the newest generation's pack; older generations may still be in the cloud.
                val target = files.maxByOrNull {
                    it.path.substringAfterLast('/').substringBefore('-').toLongOrNull() ?: Long.MIN_VALUE
                }!!
                tamperedPath = target.path
                return files.map { if (it.path == target.path) it.copy(size = it.size + 1) else it }
            }
            return files
        }
    }

    @Test
    fun `final sync retries after a transient pack upload failure and advances the head`() {
        val cloudDir = tmp.resolve("cloud-retry")
        val worldDir = createTinyWorld(tmp.resolve("world-retry"))
        val cacheDir = tmp.resolve("cache-retry")
        var now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })
        val backend = UploadFailOnceBackend(local)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, alice, cacheDir, worldDir, events) { now }
        ExitSync.lastExitError = null
        try {
            assertTrue(session.start())
            val first = assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertEquals(1L, first.generation)

            val level = worldDir.resolve("level.dat")
            Files.write(level, Random(77).nextBytes(1400))
            Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))

            backend.failNextPackUpload.set(true)
            session.stop(finalSync = true)

            val head = LeaseJson.fromJson(local.readSmall("worlds/$cloudId/lease.json")!!.bytes).head
            assertEquals("worlds/$cloudId/manifests/2.json", head)
            assertNull(ExitSync.lastExitError)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `pack reported with wrong size by list is re-uploaded before the manifest`() {
        val cloudDir = tmp.resolve("cloud-verify")
        val worldDir = createTinyWorld(tmp.resolve("world-verify"))
        val cacheDir = tmp.resolve("cache-verify")
        var now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })
        val backend = WrongSizeListOnceBackend(local, "worlds/$cloudId/packs")
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, alice, cacheDir, worldDir, events) { now }
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            session.awaitGcForTest(5_000L)

            val level = worldDir.resolve("level.dat")
            Files.write(level, Random(88).nextBytes(1400))
            Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))

            backend.tamperNextPackList.set(true)
            val uploaded = assertIs<HostEvent.Uploaded>(session.syncNow())
            assertEquals(2L, uploaded.generation)
            val tampered = backend.tamperedPath
            assertNotNull(tampered, "packs list should have been read to verify uploads")
            assertEquals(2, backend.uploads[tampered]?.get(), "tampered pack should have been uploaded again")
            assertEquals("worlds/$cloudId/manifests/2.json", LeaseJson.fromJson(local.readSmall("worlds/$cloudId/lease.json")!!.bytes).head)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `cloud GC runs asynchronously after syncNow`() {
        val cloudDir = tmp.resolve("cloud-gc")
        val worldDir = createTinyWorld(tmp.resolve("world-gc"))
        val cacheDir = tmp.resolve("cache-gc")
        // GC keeps manifests younger than 2 h (createdAtMillis is real time), so run the cloud
        // clock 3 h ahead to let generation 1 be old enough to be collected.
        var now = System.currentTimeMillis() + 3L * 3_600_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, alice, cacheDir, worldDir, events) { now }
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            val level = worldDir.resolve("level.dat")
            for (gen in 2L..4L) {
                Files.write(level, Random(gen.toInt()).nextBytes(1200))
                Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))
                val ev = session.syncNow()
                assertIs<HostEvent.Uploaded>(ev)
            }

            session.awaitGcForTest(5_000L)
            val manifests = backend.list("worlds/$cloudId/manifests/")
                .map { it.path.substringAfterLast('/') }
                .toSet()
            assertEquals(setOf("2.json", "3.json", "4.json"), manifests)
        } finally {
            session.stop(finalSync = false)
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

    /**
     * World with four ~450 KB region chunks: chunks 0-2 are rewritten with fresh random payloads
     * each call (keyed by [changedSeed]); chunk 3 keeps [fixedChunkPayload], so after a few
     * generations the first pack is mostly dead while chunk 3 still references it.
     */
    private fun writeBigWorld(dir: Path, changedSeed: Int, fixedChunkPayload: ByteArray): Path {
        Files.createDirectories(dir.resolve("region"))
        if (!Files.exists(dir.resolve("level.dat"))) {
            Files.write(dir.resolve("level.dat"), ByteArray(2048) { 1 })
        }
        val rng = Random(changedSeed)
        val chunks = ArrayList<ChunkEntry>()
        for (idx in 0..2) {
            chunks.add(ChunkEntry(idx, 1000 + changedSeed, 2, false, rng.nextBytes(450_000)))
        }
        chunks.add(ChunkEntry(3, 12345, 2, false, fixedChunkPayload))
        val region = dir.resolve("region/r.0.0.mca")
        RegionCodec.write(region, chunks)
        Files.setLastModifiedTime(region, FileTime.fromMillis(Files.getLastModifiedTime(region).toMillis() + 2_000L))
        return dir
    }

    @Test
    fun `compaction rewrites mostly dead packs and fresh download matches source world`() {
        val cloudDir = tmp.resolve("cloud-compact")
        val worldDir = tmp.resolve("world-compact")
        val cacheDir = tmp.resolve("cache-compact")
        val fixedPayload = Random(5).nextBytes(450_000)
        writeBigWorld(worldDir, changedSeed = 1, fixedChunkPayload = fixedPayload)
        var now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, alice, cacheDir, worldDir, events) { now }
        lateinit var headManifest: Manifest
        try {
            assertTrue(session.start())
            val first = assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertEquals(1L, first.generation)
            var compacted = false
            for (gen in 2L..5L) {
                writeBigWorld(worldDir, changedSeed = gen.toInt(), fixedChunkPayload = fixedPayload)
                val uploaded = assertIs<HostEvent.Uploaded>(session.syncNow())
                assertEquals(gen, uploaded.generation)
                val head = LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head!!
                val manifest = ManifestJson.fromJson(String(backend.readSmall(head)!!.bytes, Charsets.UTF_8))
                val referenced = PackCache.referencedPacks(manifest)
                if (referenced.none { it.startsWith("1-") }) compacted = true
                if (gen == 5L) headManifest = manifest
            }
            assertTrue(compacted, "expected a sync to compact the mostly dead generation-1 pack")
            val headRefs = PackCache.referencedPacks(headManifest)
            assertFalse(headRefs.any { it.startsWith("1-") }, "head still references old gen packs: $headRefs")
            assertTrue(headRefs.any { it.startsWith("2-1000") }, "compaction pack should be referenced: $headRefs")
            val packsDir = cacheDir.resolve("packs")
            for (pack in headRefs) {
                assertTrue(Files.isRegularFile(packsDir.resolve(pack)), "referenced pack $pack should be in cache")
            }
        } finally {
            session.stop(finalSync = false)
        }

        val headPath = LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).head!!
        val joinerCache = tmp.resolve("joiner-cache-compact")
        val targetDir = tmp.resolve("saves/compacted-download")
        val downloader = WorldDownloader(backend, cloudId, joinerCache)
        downloader.download(headPath, targetDir) { _, _ -> }
        assertDirectoriesEqualByteForByte(worldDir, targetDir)
    }

    /** Throws when the lease file is written while [failCommitHead] is set, simulating a failing head commit. */
    private class CommitFailBackend(
        private val delegate: StorageBackend,
        private val leasePath: String,
    ) : StorageBackend by delegate {
        @Volatile
        var failCommitHead = false

        override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
            if (failCommitHead && path == leasePath) {
                throw IOException("simulated head commit failure")
            }
            return delegate.writeIfMatch(path, bytes, expectedEtag)
        }
    }

    @Test
    fun `effective upload interval backs off per consecutive failure and caps at 60 min`() {
        val cloudDir = tmp.resolve("cloud-backoff-calc")
        val worldDir = createTinyWorld(tmp.resolve("world-backoff-calc"))
        val cacheDir = tmp.resolve("cache-backoff-calc")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val base = 300_000L
        val session = newSession(backend, alice, cacheDir, worldDir, events, clock = { now }, uploadIntervalMillis = base)

        assertEquals(base, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(1)
        assertEquals(base, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(2)
        assertEquals(2 * base, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(3)
        assertEquals(4 * base, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(4)
        assertEquals(8 * base, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(5)
        assertEquals(3_600_000L, session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(10)
        assertEquals(minOf(16 * base, 3_600_000L), session.effectiveUploadIntervalMillis())
        session.setConsecutiveSyncFailuresForTest(0)
        assertEquals(base, session.effectiveUploadIntervalMillis())
    }

    @Test
    fun `failing commits back off the interval and a successful sync resets it`() {
        val cloudDir = tmp.resolve("cloud-backoff-sync")
        val worldDir = createTinyWorld(tmp.resolve("world-backoff-sync"))
        val cacheDir = tmp.resolve("cache-backoff-sync")
        var now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })
        val backend = CommitFailBackend(local, "worlds/$cloudId/lease.json")
        val events = LinkedBlockingQueue<HostEvent>()
        val base = 300_000L
        val session = newSession(backend, alice, cacheDir, worldDir, events, clock = { now }, uploadIntervalMillis = base)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            assertEquals(base, session.effectiveUploadIntervalMillis())

            val level = worldDir.resolve("level.dat")
            fun writeLevel(seed: Int) {
                Files.write(level, Random(seed).nextBytes(1300))
                Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))
            }

            writeLevel(201)
            backend.failCommitHead = true
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(base, session.effectiveUploadIntervalMillis())
            writeLevel(202)
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(2 * base, session.effectiveUploadIntervalMillis())
            writeLevel(203)
            assertIs<HostEvent.Error>(session.syncNow())
            assertEquals(4 * base, session.effectiveUploadIntervalMillis())

            backend.failCommitHead = false
            writeLevel(204)
            assertIs<HostEvent.Uploaded>(session.syncNow())
            assertEquals(base, session.effectiveUploadIntervalMillis())

            assertIs<HostEvent.NothingChanged>(session.syncNow())
            assertEquals(base, session.effectiveUploadIntervalMillis())
        } finally {
            backend.failCommitHead = false
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `successful sync keeps uploaded packs and previous download cache in packs dir`() {
        val cloudDir = tmp.resolve("cloud-cache")
        val worldDir = createTinyWorld(tmp.resolve("world-cache"))
        val cacheDir = tmp.resolve("cache-packs")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, alice, cacheDir, worldDir, events) { now }
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            val packsDir = cacheDir.resolve("packs")
            val manifest1 = ManifestJson.fromJson(
                String(backend.readSmall("worlds/$cloudId/manifests/1.json")!!.bytes, Charsets.UTF_8),
            )
            val gen1Packs = PackCache.referencedPacks(manifest1)
            assertTrue(gen1Packs.isNotEmpty())
            for (p in gen1Packs) {
                assertTrue(Files.isRegularFile(packsDir.resolve(p)), "uploaded pack $p should be in packs cache")
            }

            // A pack referenced by the previous upload is already in the shared cache:
            // remember its bytes, plus a stale unreferenced pack that prune should remove.
            val preservedPack = gen1Packs.first()
            val preservedBytes = Files.readAllBytes(packsDir.resolve(preservedPack))
            Files.write(packsDir.resolve("99-0.pack"), ByteArray(42))

            // Change level.dat only: generation 2 reuses the gen 1 pack for unchanged region
            // chunks and writes the new file into a new pack. The sync must not wipe packsDir.
            val level = worldDir.resolve("level.dat")
            Files.write(level, Random(77).nextBytes(1300))
            Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))
            assertIs<HostEvent.Uploaded>(session.syncNow())

            val manifest2 = ManifestJson.fromJson(
                String(backend.readSmall("worlds/$cloudId/manifests/2.json")!!.bytes, Charsets.UTF_8),
            )
            val gen2Packs = PackCache.referencedPacks(manifest2)
            assertTrue(gen2Packs.containsAll(gen1Packs), "gen 2 should still reference ${gen1Packs - gen2Packs}")
            assertTrue(gen2Packs.size > gen1Packs.size, "gen 2 should add at least one new pack")
            for (p in gen2Packs) {
                assertTrue(Files.isRegularFile(packsDir.resolve(p)), "pack $p should be in packs cache after sync")
            }
            assertContentEquals(preservedBytes, Files.readAllBytes(packsDir.resolve(preservedPack)))
            assertFalse(Files.exists(packsDir.resolve("99-0.pack")), "unreferenced pack should have been pruned")
        } finally {
            session.stop(finalSync = false)
        }
    }
}
