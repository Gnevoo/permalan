// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Holder
import dev.permalan.sync.SlowDiskException
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import dev.permalan.testutil.FlakyBackend
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostSessionSlowDiskTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-slow-disk"
    private val alice = Holder("id-alice", "Alice")

    private fun createTinyWorld(dir: Path, seed: Int = 42): Path {
        Files.createDirectories(dir.resolve("region"))
        val rng = Random(seed)
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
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
        events: LinkedBlockingQueue<HostEvent>,
        prepareStaging: (staging: Path, freshSave: Boolean) -> Unit,
    ): HostSession {
        val now = 1_000_000L
        return HostSession(
            backend = backend,
            cloudId = cloudId,
            self = alice,
            modsHash = "mods-hash",
            mcVersion = "1.21.1",
            cacheDir = cacheDir,
            prepareStaging = prepareStaging,
            events = { events.add(it) },
            uploadIntervalMillis = 60_000L,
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

    private fun drainEvents(events: LinkedBlockingQueue<HostEvent>): List<HostEvent> {
        val drained = ArrayList<HostEvent>()
        events.drainTo(drained)
        return drained
    }

    private fun mutateLevel(worldDir: Path, seed: Int) {
        val level = worldDir.resolve("level.dat")
        Files.write(level, Random(seed).nextBytes(1200))
        Files.setLastModifiedTime(level, FileTime.fromMillis(Files.getLastModifiedTime(level).toMillis() + 2_000L))
    }

    private class ControlledStaging(private val worldDir: Path) {
        @Volatile
        var mode: String = "ok"

        val calls = AtomicInteger(0)

        @Volatile
        var enteredLatch: CountDownLatch = CountDownLatch(0)

        @Volatile
        var releaseLatch: CountDownLatch = CountDownLatch(0)

        fun prepare(staging: Path, freshSave: Boolean) {
            when (mode) {
                "ok" -> {
                    calls.incrementAndGet()
                    StagingMirror.mirror(worldDir, staging)
                }
                "slowSave" -> {
                    calls.incrementAndGet()
                    throw SlowDiskException(
                        SlowDiskException.Stage.SAVE,
                        15,
                        "Saving the world took more than 15 s (slow disk)",
                    )
                }
                "skip" -> {
                    calls.incrementAndGet()
                    throw SyncSkippedException("the world is being saved for exit")
                }
                "block" -> {
                    calls.incrementAndGet()
                    enteredLatch.countDown()
                    releaseLatch.await(5, TimeUnit.SECONDS)
                    StagingMirror.mirror(worldDir, staging)
                }
                else -> error("Unknown mode: $mode (freshSave=$freshSave)")
            }
        }
    }

    @Test
    fun `slow disk lengthens interval and notifies player once`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-1"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-1"), seed = 1)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-1"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            drainEvents(events)

            staging.mode = "slowSave"

            val err1 = assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(err1.message.contains("slow disk"), err1.message)
            assertTrue(err1.message.contains("retrying in"), err1.message)
            assertEquals(120_000L, session.effectiveUploadIntervalMillis())

            val err2 = assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(err2.message.contains("slow disk"), err2.message)
            assertTrue(err2.message.contains("retrying in"), err2.message)
            assertEquals(240_000L, session.effectiveUploadIntervalMillis())

            val err3 = assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(err3.message.contains("slow disk"), err3.message)
            assertTrue(err3.message.contains("retrying in"), err3.message)
            assertEquals(240_000L, session.effectiveUploadIntervalMillis())

            val slowEvents = drainEvents(events).filterIsInstance<HostEvent.SlowDisk>()
            assertEquals(1, slowEvents.size)
            assertEquals(2L, slowEvents.single().intervalMinutes)
            assertEquals(2, session.slowDiskLevelForTest())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `slow disk failures do not count as cloud failures`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-2"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-2"), seed = 2)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-2"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            staging.mode = "slowSave"
            repeat(3) {
                assertIs<HostEvent.Error>(session.syncNow())
            }

            staging.mode = "ok"
            mutateLevel(worldDir, 200)
            assertIs<HostEvent.Uploaded>(session.syncNow())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `skipped sync is not an error`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-3"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-3"), seed = 3)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-3"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))
            drainEvents(events)

            staging.mode = "skip"
            assertIs<HostEvent.Skipped>(session.syncNow())

            val drained = drainEvents(events)
            assertTrue(drained.none { it is HostEvent.Error }, "Unexpected error event: $drained")
            assertEquals(60_000L, session.effectiveUploadIntervalMillis())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `only one sync runs at a time`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-4"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-4"), seed = 4)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-4"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            staging.calls.set(0)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            staging.enteredLatch = entered
            staging.releaseLatch = release
            staging.mode = "block"

            val resultA = AtomicReference<HostEvent>()
            val threadA = Thread({ resultA.set(session.syncNow()) }, "test-sync-A")
            threadA.start()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS), "syncNow did not enter prepareStaging")

                val startNanos = System.nanoTime()
                val idleResult = session.syncIfIdle()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

                assertNull(idleResult)
                assertTrue(elapsedMs < 1_000L, "syncIfIdle took $elapsedMs ms")
                assertEquals(1, staging.calls.get())
            } finally {
                release.countDown()
                threadA.join(5_000L)
            }

            assertFalse(threadA.isAlive, "thread A did not finish in time")
            val ev = resultA.get()
            assertTrue(ev is HostEvent.Uploaded || ev is HostEvent.NothingChanged, "Unexpected result: $ev")
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `pausePeriodicUploads stops automatic syncs but allows final sync`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-5"), clock = { 1_000_000L })
        val worldDir = createTinyWorld(tmp.resolve("world-5"), seed = 5)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(local, tmp.resolve("cache-5"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            staging.calls.set(0)
            session.pausePeriodicUploads()

            assertNull(session.syncIfIdle())
            assertEquals(0, staging.calls.get())

            session.onWorldSaved()
            Thread.sleep(300L)
            assertEquals(0, staging.calls.get())

            session.stop(finalSync = true)
            assertEquals(1, staging.calls.get())
        } finally {
            session.stop(finalSync = false)
        }
    }

    @Test
    fun `dropping and slow network produce plain error then recover`() {
        val local = LocalFolderBackend(tmp.resolve("cloud-6"), clock = { 1_000_000L })
        val backend = FlakyBackend(local)
        val worldDir = createTinyWorld(tmp.resolve("world-6"), seed = 6)
        val staging = ControlledStaging(worldDir)
        val events = LinkedBlockingQueue<HostEvent>()
        val session = newSession(backend, tmp.resolve("cache-6"), events, staging::prepare)
        try {
            assertTrue(session.start())
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events))

            mutateLevel(worldDir, 600)
            backend.uploadException = { SocketTimeoutException("Read timed out") }
            val err = assertIs<HostEvent.Error>(session.syncNow())
            assertTrue(err.message.contains("did not answer in time"), err.message)

            backend.clearFaults()
            backend.uploadDelayMillis = 200L
            assertIs<HostEvent.Uploaded>(session.syncNow())
        } finally {
            session.stop(finalSync = false)
        }
    }
}
