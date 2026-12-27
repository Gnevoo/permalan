// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Minecraft stores a chunk again although nothing in it has changed except the time it was stored (LastUpdate, which
 * the game never reads) and how long players have been near it (InhabitedTime, which makes monsters a little stronger
 * over 50 hours). Those were most of every upload to the cloud. Such a chunk stays there as it was, until something
 * else in it changes or the time players have spent near it is off by [INHABITED_TICKS].
 * Before Minecraft 1.18 both times are inside the chunk's "Level" compound.
 */
object SameChunk {
    /** Five minutes: compared with what the cloud has, so it never adds up. */
    const val INHABITED_TICKS = 6_000L

    private const val LONG = 4
    private const val COMPOUND = 10

    /** The payloads of a chunk in a "region" folder. False when in doubt. */
    fun same(old: ByteArray, new: ByteArray, compressionType: Int): Boolean = try {
        val a = ChunkPosCheck.decompress(old, compressionType)
        val b = ChunkPosCheck.decompress(new, compressionType)
        a != null && b != null && same(a, b)
    } catch (_: Exception) {
        false
    }

    private fun same(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        if (a.contentEquals(b)) return true
        val times = HashMap<String, Int>()
        val buffer = ByteBuffer.wrap(b)
        roots(buffer) { name, type, at -> if (type == LONG && (name == "LastUpdate" || name == "InhabitedTime")) times[name] = at }
        val before = ByteBuffer.wrap(a.copyOf())
        // With the times made equal nothing may be left. That includes the names in front of them.
        times["InhabitedTime"]?.let { if (abs(before.getLong(it) - buffer.getLong(it)) > INHABITED_TICKS) return false }
        for (at in times.values) before.putLong(at, buffer.getLong(at))
        return before.array().contentEquals(b)
    }

    private fun roots(b: ByteBuffer, found: (name: String, type: Int, at: Int) -> Unit) {
        require(b.get().toInt() == COMPOUND) { "not a compound" }
        skip(b, b.short.toInt() and 0xFFFF)
        tags(b, root = true, found)
    }

    private fun tags(b: ByteBuffer, root: Boolean, found: (name: String, type: Int, at: Int) -> Unit) {
        while (true) {
            val type = b.get().toInt()
            if (type == 0) return
            val name = String(ByteArray(b.short.toInt() and 0xFFFF).also { b.get(it) }, Charsets.UTF_8)
            if (root && type == COMPOUND && name == "Level") {
                tags(b, root = false, found)
            } else {
                found(name, type, b.position())
                value(b, type)
            }
        }
    }

    private fun skip(b: ByteBuffer, bytes: Int) {
        require(bytes >= 0)
        b.position(b.position() + bytes)
    }

    private fun value(b: ByteBuffer, type: Int) {
        when (type) {
            1 -> skip(b, 1)
            2 -> skip(b, 2)
            3, 5 -> skip(b, 4)
            4, 6 -> skip(b, 8)
            7 -> skip(b, b.int)
            8 -> skip(b, b.short.toInt() and 0xFFFF)
            9 -> {
                val element = b.get().toInt()
                val size = b.int
                if (size > 0) repeat(size) { value(b, element) }
            }
            10 -> while (true) {
                val inner = b.get().toInt()
                if (inner == 0) break
                skip(b, b.short.toInt() and 0xFFFF)
                value(b, inner)
            }
            11 -> skip(b, Math.multiplyExact(b.int, 4))
            12 -> skip(b, Math.multiplyExact(b.int, 8))
            else -> throw IllegalArgumentException("unknown tag $type")
        }
    }
}
