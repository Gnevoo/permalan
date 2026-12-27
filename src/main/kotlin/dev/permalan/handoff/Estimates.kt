// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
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

    companion object {
        private const val WINDOW_MS = 30_000L
    }
}

/**
 * Whether [bytes] more fit in a game that uses [used], has got [total] from the computer and may get [max], and in the
 * computer, which has [free] and needs some for itself.
 */
fun fitsInMemory(bytes: Long, used: Long, total: Long, max: Long, free: () -> Long): Boolean {
    if (max - used < bytes) return false
    val more = bytes - (total - used)
    return more <= 0 || free() > more + COMPUTER_SPARE_BYTES
}

private const val COMPUTER_SPARE_BYTES = 512L shl 20

/**
 * How much free memory it takes to load the world's data ahead of time. The copy has loaded the same data once to open,
 * so it is less than what the game has grown by since [before]: 0.14 of 0.6 GB in Cobbleverse, 0.3 of 0.5 in All the
 * Mods 11. What is thrown away while loading needs some room as well.
 */
class EarlyLoad(private val before: Long) {
    /**
     * With [now] in use, seen since the copy is open and not before. Garbage in it only makes this more, so it can be
     * relied on from the first moment. Without a number to rely on, what is enough for any modpack.
     */
    fun needed(now: Long): Long {
        val copy = now - before
        return if (copy !in LEAST_BYTES..MOST_BYTES) MOST_BYTES else minOf(copy + ROOM_BYTES, MOST_BYTES)
    }

    companion object {
        const val MOST_BYTES = 1_536L shl 20
        const val ROOM_BYTES = 512L shl 20

        /** Not even without mods it takes less: something else has been collected in the meantime. */
        const val LEAST_BYTES = 64L shl 20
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
