package dev.permalan.handoff

/**
 * Memory in use without the garbage that has not been collected yet: the least seen in the last half minute to a
 * minute, in which a game with little room has collected several times.
 */
class MemoryUse(private val read: () -> Long) {
    private var since = 0L
    private var previous = Long.MAX_VALUE
    private var current = Long.MAX_VALUE

    val used: Long get() = minOf(previous, current)

    fun sample(nowMs: Long) {
        if (nowMs - since > WINDOW_MS) {
            since = nowMs
            previous = current
            current = Long.MAX_VALUE
        }
        current = minOf(current, read())
    }

    private companion object {
        const val WINDOW_MS = 30_000L
    }
}

/** Whether the next host will have caught up in time, so that nobody waits for what cannot be. */
class CatchUp(private val limitMs: Long) {
    private var first = -1

    fun possible(elapsedMs: Long, behind: Int): Boolean {
        if (first < 0) first = behind
        if (elapsedMs < OBSERVE_MS || behind < FEW) return true
        val perMs = (first - behind).toDouble() / elapsedMs
        return perMs * (limitMs - elapsedMs) * TOLERANCE >= behind
    }

    private companion object {
        const val OBSERVE_MS = 6_000L
        const val FEW = 50
        const val TOLERANCE = 1.5
    }
}
