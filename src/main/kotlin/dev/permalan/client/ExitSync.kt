// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.permalan.PermaLan
import java.util.concurrent.atomic.AtomicReference

/**
 * State of the final cloud sync that runs while leaving a world, with its timeout budget.
 *
 * The sync starts with a deadline of [TIMEOUT_MILLIS] from [begin]. On top of that, every
 * attempt is guaranteed [attemptBudgetMillis] (its even share of [TIMEOUT_MILLIS], at least
 * [MIN_ATTEMPT_MILLIS]) from the moment it actually starts, and a pending retry keeps the
 * deadline alive through its retry time plus that same share. So the timeout never cuts a
 * running attempt short or fires during a retry wait. [worstCaseBudgetMillis] is the longest
 * a full exit sync can take under these rules; HostSession.stop joins its final-sync thread
 * for that same total so the save screen and the upload thread end together.
 */
object ExitSync {
    const val TIMEOUT_MILLIS = 180_000L

    /** Least time one attempt gets from its start, whatever [maxAttempts] asks for. */
    const val MIN_ATTEMPT_MILLIS = 60_000L

    /** Time one attempt gets from its start: an even share of [TIMEOUT_MILLIS], never under [MIN_ATTEMPT_MILLIS]. */
    fun attemptBudgetMillis(maxAttempts: Int): Long =
        maxOf(TIMEOUT_MILLIS / maxAttempts.coerceAtLeast(1), MIN_ATTEMPT_MILLIS)

    /** Longest wall-clock time a full exit sync can take with [maxAttempts] attempts and [retryDelaysMillis] of retry waits. */
    fun worstCaseBudgetMillis(maxAttempts: Int, retryDelaysMillis: Long): Long =
        TIMEOUT_MILLIS + (maxAttempts.coerceAtLeast(1) - 1) * attemptBudgetMillis(maxAttempts) + retryDelaysMillis

    /** One consistent view of the final-sync state; replaced as a whole, never mutated. */
    data class State(
        val running: Boolean = false,
        val doneBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val finished: Boolean = false,
        val timedOut: Boolean = false,
        val quitAfterSync: Boolean = false,
        val startedAtMillis: Long = 0L,
        val lastExitError: String? = null,
        val attempt: Int = 1,
        val maxAttempts: Int = 1,
        val retryAtMillis: Long = 0L,
        val attemptError: String? = null,
        val deadlineMillis: Long = 0L,
    )

    private val state = AtomicReference(State())

    /** Read once and use the fields of the returned value, so they all come from the same moment. */
    fun snapshot(): State = state.get()

    val running: Boolean get() = state.get().running
    val doneBytes: Long get() = state.get().doneBytes
    val totalBytes: Long get() = state.get().totalBytes
    val finished: Boolean get() = state.get().finished
    val timedOut: Boolean get() = state.get().timedOut
    val startedAtMillis: Long get() = state.get().startedAtMillis

    var quitAfterSync: Boolean
        get() = state.get().quitAfterSync
        set(value) {
            state.updateAndGet { it.copy(quitAfterSync = value) }
        }

    var lastExitError: String?
        get() = state.get().lastExitError
        set(value) {
            state.updateAndGet { it.copy(lastExitError = value) }
        }

    /** Clears [quitAfterSync] and returns the value it had. */
    fun takeQuitAfterSync(): Boolean = state.getAndUpdate { it.copy(quitAfterSync = false) }.quitAfterSync

    fun begin(now: Long = System.currentTimeMillis()) {
        state.updateAndGet {
            it.copy(
                doneBytes = 0L,
                totalBytes = 0L,
                finished = false,
                timedOut = false,
                startedAtMillis = now,
                deadlineMillis = now + TIMEOUT_MILLIS,
                running = true,
                attempt = 1,
                maxAttempts = 1,
                retryAtMillis = 0L,
                attemptError = null,
            )
        }
    }

    /**
     * An exit-sync attempt starts now: records its 1-based number, clears any pending retry wait,
     * and makes sure the deadline leaves this attempt its full [attemptBudgetMillis].
     */
    fun beginAttempt(attempt: Int, maxAttempts: Int, now: Long = System.currentTimeMillis()) {
        state.updateAndGet {
            if (!it.running) {
                it
            } else {
                it.copy(
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    retryAtMillis = 0L,
                    deadlineMillis = maxOf(it.deadlineMillis, now + attemptBudgetMillis(maxAttempts)),
                )
            }
        }
    }

    /**
     * An attempt failed and a retry follows at [retryAtMillis]; keeps the short [error] as the reason
     * and extends the deadline through the wait plus the next attempt's [attemptBudgetMillis].
     */
    fun awaitRetry(attempt: Int, maxAttempts: Int, error: String, retryAtMillis: Long) {
        state.updateAndGet {
            if (it.running) {
                it.copy(
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    attemptError = error,
                    retryAtMillis = retryAtMillis,
                    deadlineMillis = maxOf(it.deadlineMillis, retryAtMillis + attemptBudgetMillis(maxAttempts)),
                )
            } else {
                it
            }
        }
    }

    fun updateProgress(done: Long, total: Long) {
        state.updateAndGet { if (it.running) it.copy(doneBytes = done, totalBytes = total) else it }
    }

    fun complete() {
        state.updateAndGet { it.copy(running = false, finished = true) }
    }

    fun checkTimeout(now: Long = System.currentTimeMillis()): Boolean {
        while (true) {
            val current = state.get()
            if (!current.running) return current.timedOut
            if (now < current.deadlineMillis) return false
            val next = current.copy(timedOut = true, running = false, finished = true)
            if (state.compareAndSet(current, next)) {
                if (!current.timedOut) {
                    PermaLan.LOG.warn("Final cloud sync timed out after {} ms; continuing exit", now - current.startedAtMillis)
                }
                return true
            }
        }
    }

    fun consumeFinished() {
        state.updateAndGet {
            it.copy(
                finished = false,
                timedOut = false,
                doneBytes = 0L,
                totalBytes = 0L,
                attempt = 1,
                maxAttempts = 1,
                retryAtMillis = 0L,
                attemptError = null,
                deadlineMillis = 0L,
            )
        }
    }
}

/** First line of [msg], trimmed and shortened to at most [maxChars] characters with a trailing "…". */
internal fun shortReason(msg: String?, maxChars: Int = 80): String {
    val first = msg.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "error"
    if (maxChars <= 1) return "…"
    return if (first.length <= maxChars) first else first.take(maxChars - 1).trimEnd() + "…"
}
