package dev.permalan.handoff

/**
 * Memory in use without the garbage that has not been collected yet: the least seen in the last half minute to a
 * minute, in which a game with little room has collected several times.
 */
class MemoryUse(private val read: () -> Long) {
    private var since = 0L
    @Volatile private var previous = Long.MAX_VALUE
    @Volatile private var current = Long.MAX_VALUE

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
        // A little more or less says nothing: while it loads the world's data the next host does not work on the rest.
        if (elapsedMs < OBSERVE_MS || first < MANY || behind < MANY / 2) return true
        val perMs = (first - behind).toDouble() / elapsedMs
        return perMs * (limitMs - elapsedMs) * TOLERANCE >= behind
    }

    private companion object {
        const val OBSERVE_MS = 12_000L
        const val MANY = 300
        const val TOLERANCE = 2.5
    }
}

/**
 * How much the next host may still have to do when the world is stopped. Nothing at first; while people play something
 * new arrives all the time, and a busy computer never gets to the end of it. Better a slightly longer pause than none
 * of this and everybody waiting for the cloud.
 */
fun behindAllowed(elapsedMs: Long): Int = ((elapsedMs - 5_000) / 100).coerceIn(0, 100).toInt()
