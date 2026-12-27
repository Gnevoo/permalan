// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.sync.SlowDiskException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveWorldCopyTest {

    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fake-server").apply { isDaemon = true }
    }

    @AfterEach
    fun tearDown() {
        exec.shutdownNow()
        exec.awaitTermination(2, TimeUnit.SECONDS)
    }

    @Test
    fun `happy path runs save pause settle copy resume in order`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val noSave = AtomicBoolean(false)
        val resumes = AtomicInteger(0)
        val callerThread = Thread.currentThread()

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = {
                assertEquals("fake-server", Thread.currentThread().name)
                events.add("save")
            },
            pauseSaving = {
                assertEquals("fake-server", Thread.currentThread().name)
                events.add("pause")
                noSave.set(true)
                val undo: () -> Unit = {
                    events.add("resume")
                    resumes.incrementAndGet()
                    noSave.set(false)
                }
                undo
            },
            settle = {
                events.add("settle")
                0L
            },
            serverTaskTimeoutMillis = 300L,
        )

        val timings = copier.take(freshSave = false) {
            assertEquals(callerThread, Thread.currentThread())
            assertTrue(noSave.get(), "noSave should be true during copy")
            events.add("copy")
        }

        assertEquals(listOf("save", "pause", "settle", "copy", "resume"), events)
        assertFalse(noSave.get())
        assertEquals(1, resumes.get())
        assertTrue(timings.saveMillis >= 0L)
        assertTrue(timings.settleMillis >= 0L)
        assertTrue(timings.copyMillis >= 0L)
    }

    @Test
    fun `freshSave skips saveWorld and still runs copy`() {
        val saveCalls = AtomicInteger(0)
        val copyCalls = AtomicInteger(0)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = { saveCalls.incrementAndGet() },
            pauseSaving = { {} },
            settle = { 0L },
            serverTaskTimeoutMillis = 300L,
        )

        copier.take(freshSave = true) {
            copyCalls.incrementAndGet()
        }

        assertEquals(0, saveCalls.get())
        assertEquals(1, copyCalls.get())
    }

    @Test
    fun `slow save times out returns BUSY while blocked does not leak noSave and recovers`() {
        val blockSave = AtomicBoolean(true)
        val releaseSave = CountDownLatch(1)
        val noSave = AtomicBoolean(false)
        val pauseCalls = AtomicInteger(0)
        val copyCalls = AtomicInteger(0)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = {
                if (blockSave.get()) releaseSave.await(2, TimeUnit.SECONDS)
            },
            pauseSaving = {
                pauseCalls.incrementAndGet()
                noSave.set(true)
                val undo: () -> Unit = { noSave.set(false) }
                undo
            },
            settle = { 0L },
            serverTaskTimeoutMillis = 300L,
        )

        val saveEx = assertFailsWith<SlowDiskException> {
            copier.take(freshSave = false) { copyCalls.incrementAndGet() }
        }
        assertEquals(SlowDiskException.Stage.SAVE, saveEx.stage)

        val busyEx = assertFailsWith<SlowDiskException> {
            copier.take(freshSave = false) { copyCalls.incrementAndGet() }
        }
        assertEquals(SlowDiskException.Stage.BUSY, busyEx.stage)
        assertEquals(0, copyCalls.get())

        blockSave.set(false)
        releaseSave.countDown()
        exec.submit {}.get(2, TimeUnit.SECONDS)

        assertFalse(noSave.get())
        assertEquals(0, pauseCalls.get())

        copier.take(freshSave = false) { copyCalls.incrementAndGet() }
        assertEquals(1, copyCalls.get())
        assertFalse(noSave.get())
    }

    @Test
    fun `copy failure rethrows and still resumes saving`() {
        val noSave = AtomicBoolean(false)
        val resumes = AtomicInteger(0)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = {},
            pauseSaving = {
                noSave.set(true)
                val undo: () -> Unit = {
                    resumes.incrementAndGet()
                    noSave.set(false)
                }
                undo
            },
            settle = { 0L },
            serverTaskTimeoutMillis = 300L,
        )

        val ex = assertFailsWith<IOException> {
            copier.take(freshSave = false) { throw IOException("boom") }
        }

        assertEquals("boom", ex.message)
        assertFalse(noSave.get())
        assertEquals(1, resumes.get())
    }

    @Test
    fun `resumeNowOnServerThread runs undo only once`() {
        val noSave = AtomicBoolean(false)
        val resumes = AtomicInteger(0)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = {},
            pauseSaving = {
                noSave.set(true)
                val undo: () -> Unit = {
                    resumes.incrementAndGet()
                    noSave.set(false)
                }
                undo
            },
            settle = { 0L },
            serverTaskTimeoutMillis = 300L,
        )

        copier.take(freshSave = false) {
            copier.resumeNowOnServerThread()
        }

        assertEquals(1, resumes.get())
        assertFalse(noSave.get())
    }

    @Test
    fun `saveWorld exception is rethrown without pausing saving`() {
        val pauseCalls = AtomicInteger(0)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = { throw IllegalStateException("disk full") },
            pauseSaving = {
                pauseCalls.incrementAndGet()
                val undo: () -> Unit = {}
                undo
            },
            settle = { 0L },
            serverTaskTimeoutMillis = 300L,
        )

        val ex = assertFailsWith<IllegalStateException> {
            copier.take(freshSave = false) {}
        }

        assertEquals("disk full", ex.message)
        assertEquals(0, pauseCalls.get())
    }

    @Test
    fun `serverTaskRunning is true while saveWorld runs and false after`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val copier = LiveWorldCopy(
            runOnServer = { r -> exec.submit(r) },
            saveWorld = {
                entered.countDown()
                release.await(2, TimeUnit.SECONDS)
            },
            pauseSaving = { {} },
            settle = { 0L },
            serverTaskTimeoutMillis = 1_500L,
        )

        val caller = Executors.newSingleThreadExecutor()
        try {
            val future = caller.submit { copier.take(freshSave = false) {} }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(copier.serverTaskRunning())
            release.countDown()
            future.get(2, TimeUnit.SECONDS)
            assertFalse(copier.serverTaskRunning())
        } finally {
            caller.shutdownNow()
        }
    }
}
