// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostSessionParallelTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-parallel"
    private val alice = Holder("id-alice", "Alice")

    private class ParallelRecordingBackend(
        private val delegate: LocalFolderBackend,
        override val maxBlobBytes: Long = 4096L,
        override val uploadParallelism: Int = 3,
        private val delayMs: Long = 80L,
        private val failOnUploadNumber: Int? = null,
    ) : StorageBackend by delegate {
        private val active = AtomicInteger(0)
        private val uploadCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val uploadedPaths: MutableList<String> = Collections.synchronizedList(ArrayList())
        val manifestSeenBeforeAllPacks = AtomicInteger(0)

        override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
            val callNum = uploadCount.incrementAndGet()
            val nowActive = active.incrementAndGet()
            maxConcurrent.accumulateAndGet(nowActive, ::maxOf)
            try {
                val total = Files.size(file)
                progress(total / 2)
                Thread.sleep(delayMs)
                if (failOnUploadNumber != null && callNum == failOnUploadNumber) {
                    throw IOException("Simulated upload failure #$callNum")
                }
                delegate.upload(path, file, progress)
                uploadedPaths.add(path)
            } finally {
                active.decrementAndGet()
            }
        }

        override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
            if (path.contains("/manifests/") && active.get() > 0) {
                manifestSeenBeforeAllPacks.incrementAndGet()
            }
            return delegate.writeIfMatch(path, bytes, expectedEtag)
        }
    }

    private fun createMultiPackWorld(dir: Path, rng: Random = Random(123)): Path {
        Files.createDirectories(dir.resolve("region"))
        Files.write(dir.resolve("level.dat"), rng.nextBytes(3000))
        val chunks = (0 until 6).map { idx ->
            ChunkEntry(
                index = idx,
                timestamp = 12345 + idx,
                compressionType = 2,
                external = false,
                payload = rng.nextBytes(2600),
            )
        }
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: StorageBackend,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
        clock: () -> Long,
    ): HostSession = HostSession(
        backend = backend,
        cloudId = cloudId,
        self = alice,
        modsHash = "mods-abc",
        mcVersion = "1.21.1",
        cacheDir = cacheDir,
        prepareStaging = { staging, _ -> StagingMirror.mirror(worldDir, staging) },
        events = { events.add(it) },
        uploadIntervalMillis = 3_600_000L,
        heartbeatIntervalMillis = 3_600_000L,
        leaseClock = clock,
    )

    private fun awaitNonProgressEvents(events: LinkedBlockingQueue<HostEvent>): Pair<List<HostEvent.Progress>, HostEvent> {
        val progress = ArrayList<HostEvent.Progress>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L)
            val ev = events.poll(remainingMs, TimeUnit.MILLISECONDS)
                ?: throw AssertionError("Timed out waiting for HostEvent")
            when (ev) {
                is HostEvent.Progress -> progress.add(ev)
                is HostEvent.SyncStarted -> Unit
                else -> return progress to ev
            }
        }
    }

    @Test
    fun `uploads multiple packs in parallel and commits manifest only after all succeed`() {
        val cloudDir = tmp.resolve("cloud")
        val worldDir = createMultiPackWorld(tmp.resolve("world"))
        val cacheDir = tmp.resolve("cache")
        val now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })
        val backend = ParallelRecordingBackend(local, maxBlobBytes = 4096L, uploadParallelism = 3, delayMs = 80L)

        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events) { now }
        try {
            assertTrue(session.start())
            val (progressEvents, terminal) = awaitNonProgressEvents(events)
            val uploaded = assertIs<HostEvent.Uploaded>(terminal)
            assertEquals(1L, uploaded.generation)
            assertEquals(6, uploaded.chunksChanged)

            assertTrue(backend.uploadedPaths.size >= 4, "Expected several packs, got ${backend.uploadedPaths.size}")
            assertTrue(backend.maxConcurrent.get() > 1, "Expected concurrency > 1, got ${backend.maxConcurrent.get()}")
            assertTrue(backend.maxConcurrent.get() <= 3, "Expected concurrency <= 3, got ${backend.maxConcurrent.get()}")
            assertEquals(0, backend.manifestSeenBeforeAllPacks.get())

            val remotePacks = backend.list("worlds/$cloudId/packs/").map { it.path }.toSet()
            assertEquals(backend.uploadedPaths.toSet(), remotePacks)

            val expectedHead = "worlds/$cloudId/manifests/1.json"
            assertNotNull(backend.readSmall(expectedHead))
            val leaseBytes = backend.readSmall("worlds/$cloudId/lease.json")?.bytes
            assertNotNull(leaseBytes)
            assertEquals(expectedHead, LeaseJson.fromJson(leaseBytes).head)

            assertTrue(progressEvents.isNotEmpty())
            var prevDone = 0L
            for (p in progressEvents) {
                assertTrue(p.doneBytes in prevDone..p.totalBytes, "Non-monotonic or out-of-bounds progress: $p (prev=$prevDone)")
                prevDone = p.doneBytes
            }
            assertEquals(progressEvents.last().totalBytes, progressEvents.last().doneBytes)
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `failure in one parallel upload aborts sync without writing manifest`() {
        val cloudDir = tmp.resolve("cloud-fail")
        val worldDir = createMultiPackWorld(tmp.resolve("world-fail"))
        val cacheDir = tmp.resolve("cache-fail")
        val now = 1_000_000L
        val local = LocalFolderBackend(cloudDir, clock = { now })
        val backend = ParallelRecordingBackend(
            local,
            maxBlobBytes = 4096L,
            uploadParallelism = 3,
            delayMs = 80L,
            failOnUploadNumber = 2,
        )

        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, cacheDir, worldDir, events) { now }
        try {
            assertTrue(session.start())
            val (_, terminal) = awaitNonProgressEvents(events)
            val err = assertIs<HostEvent.Error>(terminal)
            assertTrue(err.message.contains("Simulated upload failure"), "Unexpected error: ${err.message}")

            assertNull(backend.readSmall("worlds/$cloudId/manifests/1.json"))
            val leaseBytes = backend.readSmall("worlds/$cloudId/lease.json")?.bytes
            assertNotNull(leaseBytes)
            assertNull(LeaseJson.fromJson(leaseBytes).head)
            assertTrue(!Files.exists(cacheDir.resolve("state.json")))
        } finally {
            session.stop(finalSync = false)
        }
    }
}
