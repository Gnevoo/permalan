// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.PermaLan
import dev.permalan.sync.SlowDiskException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Copies a running world without ever blocking the Server thread for long (1.3.2, from the Xtroz98
 * log: a flushing save froze the server for 7 min on a slow disk).
 *
 * 1. On the Server thread: a non-flushing save, like vanilla autosave ([saveWorld], skipped after
 *    vanilla's own save), then [pauseSaving] stops chunk saving while the files are copied.
 * 2. Off the Server thread: [settle] waits until Minecraft's IO worker has written the files, then
 *    the copy runs.
 * 3. Saving is resumed on the Server thread, always.
 *
 * The caller waits for step 1 at most [serverTaskTimeoutMillis]. Once it gives up, the task does
 * nothing more: it never pauses saving after the caller left (the 1.3.1 `noSave` leak). Only one
 * task is ever queued on the Server thread: while the previous one has not finished, [take] fails
 * fast with [SlowDiskException.Stage.BUSY] instead of queuing another.
 */
class LiveWorldCopy(
    private val runOnServer: (Runnable) -> Future<*>,
    private val saveWorld: () -> Unit,
    private val pauseSaving: () -> (() -> Unit),
    private val settle: () -> Long,
    private val serverTaskTimeoutMillis: Long = DEFAULT_SERVER_TASK_TIMEOUT_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Timings(val saveMillis: Long, val settleMillis: Long, val copyMillis: Long)

    /** Undo of [pauseSaving] that runs at most once, whoever gets there first. */
    private class Undo(private val action: () -> Unit) {
        private val done = AtomicBoolean(false)
        fun run() {
            if (done.compareAndSet(false, true)) action()
        }
    }

    @Volatile private var pending: Future<*>? = null
    @Volatile private var activeUndo: Undo? = null
    private val serverTaskRunning = AtomicBoolean(false)

    /** True while a PermaLAN save task runs on the Server thread (for the stall warning). */
    fun serverTaskRunning(): Boolean = serverTaskRunning.get()

    fun take(freshSave: Boolean, copy: () -> Unit): Timings {
        val previous = pending
        if (previous != null && !previous.isDone) {
            throw SlowDiskException(
                SlowDiskException.Stage.BUSY, 0L,
                "The previous world save is still running (slow disk)",
            )
        }
        val guard = Any()
        var abandoned = false
        var undo: Undo? = null
        var saveMillis = 0L
        val task = runOnServer(Runnable {
            synchronized(guard) { if (abandoned) return@Runnable }
            serverTaskRunning.set(true)
            try {
                val t0 = clock()
                if (!freshSave) saveWorld()
                val took = clock() - t0
                synchronized(guard) {
                    if (abandoned) return@Runnable
                    saveMillis = took
                    val u = Undo(pauseSaving())
                    undo = u
                    activeUndo = u
                }
            } finally {
                serverTaskRunning.set(false)
            }
        })
        pending = task
        try {
            task.get(serverTaskTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            val finished = synchronized(guard) {
                abandoned = true
                undo != null
            }
            if (!finished) {
                val s = serverTaskTimeoutMillis / 1000
                throw SlowDiskException(
                    SlowDiskException.Stage.SAVE, s,
                    "Saving the world took more than $s s (slow disk)",
                )
            }
            // It finished right at the deadline: carry on.
        } catch (e: ExecutionException) {
            val u = synchronized(guard) {
                abandoned = true
                undo
            }
            if (u != null) resume(u)
            throw (e.cause as? Exception) ?: e
        } catch (e: InterruptedException) {
            val u = synchronized(guard) {
                abandoned = true
                undo
            }
            if (u != null) resume(u)
            throw e
        }
        val u = synchronized(guard) { checkNotNull(undo) { "save task finished without pausing saving" } }
        val saved = synchronized(guard) { saveMillis }
        try {
            val s0 = clock()
            settle()
            val settleMillis = clock() - s0
            val c0 = clock()
            copy()
            return Timings(saved, settleMillis, clock() - c0)
        } finally {
            resume(u)
        }
    }

    /**
     * Server thread only: resumes saving right now if a copy still holds it paused. Called when the
     * server starts stopping, so its final save never sees saving paused, whether or not the queued
     * resume task still gets to run.
     */
    fun resumeNowOnServerThread() {
        activeUndo?.run()
    }

    private fun resume(u: Undo) {
        val f = try {
            runOnServer(Runnable { u.run() })
        } catch (e: Exception) {
            // The server no longer takes tasks (stopping): resumeNowOnServerThread covers it.
            PermaLan.LOG.debug("Could not queue the save resume: {}", e.javaClass.simpleName)
            return
        }
        try {
            f.get(serverTaskTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Still queued: it runs in order, before any later PermaLAN task, so nothing is lost.
            PermaLan.LOG.warn("The Server thread is busy; world saving resumes as soon as it is free")
        } catch (e: ExecutionException) {
            PermaLan.LOG.warn("Resuming world saving failed: {}", e.cause?.toString() ?: e.toString())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (activeUndo === u && f.isDone) activeUndo = null
        }
    }

    companion object {
        const val DEFAULT_SERVER_TASK_TIMEOUT_MILLIS = 15_000L
    }
}
