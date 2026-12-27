// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

/**
 * When something was taken from the world, which is not when it is stored: since 1.21.2, and with mods like C2ME, other
 * threads turn a chunk into data, and things may have happened in between. Moments are only counted, not timed.
 *
 * Not safe for several threads by itself.
 */
class Departures<K>(private val nanos: () -> Long = System::nanoTime) {
    private class Left(val at: Long, val nanos: Long)

    private var order = 0L
    private val leaving = HashMap<K, ArrayDeque<Left>>()

    /** This moment, after all the others. */
    fun now(): Long = ++order

    /** [key] is taken from the world now. */
    fun leaves(key: K) {
        leaving.getOrPut(key) { ArrayDeque(1) }.addLast(Left(now(), nanos()))
    }

    /** What has just left has been left there after all. */
    fun stays(key: K) {
        val all = leaving[key] ?: return
        all.removeLastOrNull()
        if (all.isEmpty()) leaving.remove(key)
    }

    /** From when [key] is that is stored now, [asked] for at some moment. They come in the order in which they have left. */
    fun arrives(key: K, asked: Long): Long {
        val all = leaving[key] ?: return asked
        val now = nanos()
        while (all.isNotEmpty() && now - all.first().nanos > LOST_NANOS) all.removeFirst() // nobody has ever stored it
        val first = all.removeFirstOrNull()
        if (all.isEmpty()) leaving.remove(key)
        return minOf(asked, first?.at ?: asked)
    }

    companion object {
        const val LOST_NANOS = 30_000_000_000L
    }
}
