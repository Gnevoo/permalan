// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

/** Thrown for every malformed, truncated or oversized wire input. */
class WireException(message: String) : Exception(message)

/** Growable big-endian writer with LEB128 varints. Single threaded. */
class ByteOut(initial: Int = 256) {
    private var buf = ByteArray(if (initial > 0) initial else 16)
    private var count = 0

    val size: Int get() = count

    private fun ensure(extra: Int) {
        val needed = count + extra
        if (needed <= buf.size) return
        val doubled = buf.size shl 1
        buf = buf.copyOf(if (doubled > needed) doubled else needed)
    }

    fun u8(v: Int): ByteOut {
        ensure(1)
        buf[count++] = v.toByte()
        return this
    }

    /** Unsigned LEB128 of the 32 bits, at most 5 bytes. */
    fun varInt(v: Int): ByteOut {
        var x = v
        while (true) {
            val b = x and 0x7F
            x = x ushr 7
            if (x == 0) {
                u8(b)
                return this
            }
            u8(b or 0x80)
        }
    }

    /** Unsigned LEB128 of the 64 bits, at most 10 bytes. */
    fun varLong(v: Long): ByteOut {
        var x = v
        while (true) {
            val b = (x and 0x7FL).toInt()
            x = x ushr 7
            if (x == 0L) {
                u8(b)
                return this
            }
            u8(b or 0x80)
        }
    }

    /** Zigzag encoding of a signed int, then varInt. */
    fun zig(v: Int): ByteOut = varInt((v shl 1) xor (v shr 31))

    fun long8(v: Long): ByteOut {
        ensure(8)
        var x = v
        var i = 8
        while (i > 0) {
            i--
            buf[count + i] = (x and 0xFF).toByte()
            x = x ushr 8
        }
        count += 8
        return this
    }

    /** varInt UTF-8 byte length followed by the UTF-8 bytes. */
    fun utf(s: String): ByteOut {
        val b = s.toByteArray(Charsets.UTF_8)
        varInt(b.size)
        return raw(b)
    }

    /** varInt length followed by the data. */
    fun bytes(b: ByteArray): ByteOut = varInt(b.size).raw(b)

    fun raw(b: ByteArray, from: Int = 0, to: Int = b.size): ByteOut {
        if (from < 0 || to < from || to > b.size) throw WireException("bad range $from..$to for ${b.size} bytes")
        val n = to - from
        ensure(n)
        System.arraycopy(b, from, buf, count, n)
        count += n
        return this
    }

    fun toByteArray(): ByteArray = buf.copyOf(count)
}

/** Reader over a fixed byte range. Every overrun, over-long varint or unchecked length throws [WireException]. */
class ByteIn(private val data: ByteArray, from: Int = 0, private val end: Int = data.size) {
    private var pos = from

    init {
        if (from < 0 || end > data.size || from > end) throw WireException("bad input range $from..$end")
    }

    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (remaining < n) throw WireException("truncated: need $n bytes, have $remaining")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xFF
    }

    fun varInt(): Int {
        var result = 0L
        var shift = 0
        while (true) {
            need(1)
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) {
                if (shift == 28 && b > 0x0F) throw WireException("varint too long")
                return result.toInt()
            }
            shift += 7
            if (shift > 28) throw WireException("varint too long")
        }
    }

    fun varLong(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            need(1)
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) {
                if (shift == 63 && b > 1) throw WireException("varlong too long")
                return result
            }
            shift += 7
            if (shift > 63) throw WireException("varlong too long")
        }
    }

    fun zig(): Int {
        val n = varInt()
        return (n ushr 1) xor -(n and 1)
    }

    fun long8(): Long {
        need(8)
        var result = 0L
        repeat(8) {
            result = (result shl 8) or (data[pos++].toLong() and 0xFF)
        }
        return result
    }

    /** varInt length + UTF-8 bytes; the length must fit [maxBytes] and the data must be present. */
    fun utf(maxBytes: Int = 32767): String {
        val len = varInt()
        if (len > maxBytes || len > remaining) throw WireException("utf length $len too large (max $maxBytes, have $remaining)")
        return String(takeRaw(len), Charsets.UTF_8)
    }

    /** varInt length + data; the length must fit [max] and the data must be present. */
    fun bytes(max: Int = Int.MAX_VALUE): ByteArray {
        val len = varInt()
        if (len > max || len > remaining) throw WireException("bytes length $len too large (max $max, have $remaining)")
        return takeRaw(len)
    }

    /** Exactly [n] bytes, no length prefix. */
    fun take(n: Int): ByteArray {
        if (n < 0 || n > remaining) throw WireException("take $n exceeds remaining $remaining")
        return takeRaw(n)
    }

    fun rest(): ByteArray = takeRaw(remaining)

    private fun takeRaw(n: Int): ByteArray {
        val out = ByteArray(n)
        System.arraycopy(data, pos, out, 0, n)
        pos += n
        return out
    }
}
