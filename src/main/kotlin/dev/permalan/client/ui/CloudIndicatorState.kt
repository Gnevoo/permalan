// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import java.util.concurrent.atomic.AtomicReference

/**
 * State machine of the cloud HUD icon, kept free of Minecraft calls so it can be tested.
 * A failure belongs to the world session that produced it: [reset] hides it.
 */
internal class CloudIndicatorState {
    enum class Phase { HIDDEN, UPLOADING, DONE, FAILED }

    /** One consistent view of the icon; replaced as a whole, never mutated. */
    data class Snapshot(
        val phase: Phase,
        val percent: Int,
        val holdUntilMs: Long,
        val fadeUntilMs: Long,
        val reason: String? = null,
    ) {
        val failed: Boolean get() = phase == Phase.FAILED
    }

    private val hiddenSnapshot = Snapshot(Phase.HIDDEN, 0, 0L, 0L)

    // Immutable snapshot swapped atomically: writers replace it, the HUD frame reads it without a lock.
    private val state = AtomicReference(hiddenSnapshot)

    fun begin() {
        state.set(Snapshot(Phase.UPLOADING, 0, 0L, 0L))
    }

    fun progress(doneBytes: Long, totalBytes: Long) {
        val pct = if (totalBytes > 0L) {
            ((doneBytes * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        } else {
            0
        }
        state.set(Snapshot(Phase.UPLOADING, pct, 0L, 0L))
    }

    fun done(now: Long = System.currentTimeMillis()) {
        state.set(Snapshot(Phase.DONE, 100, now + DONE_HOLD_MS, now + DONE_HOLD_MS + FADE_MS))
    }

    fun fail(reason: String? = null) {
        // Red until the next upload starts (begin()), the session is reset, or a later sync replaces it.
        state.set(Snapshot(Phase.FAILED, 0, Long.MAX_VALUE, Long.MAX_VALUE, reason))
    }

    /** Hides the icon and drops any failure of the world session that just ended. */
    fun reset() {
        state.set(hiddenSnapshot)
    }

    fun snapshot(): Snapshot = state.get()

    /** What to paint at [now]: a DONE whose fade is over is hidden. */
    fun visible(now: Long): Snapshot {
        val s = state.get()
        if (s.phase == Phase.DONE && now >= s.fadeUntilMs) {
            // Only hide the DONE we saw; if a writer replaced it meanwhile, show the writer's state.
            state.compareAndSet(s, hiddenSnapshot)
            return state.get()
        }
        return s
    }

    companion object {
        const val DONE_HOLD_MS = 2_000L
        const val FADE_MS = 500L
    }
}
