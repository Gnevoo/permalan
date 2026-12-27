// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

private const val DICT_SIZE = 32768

/** 64-bit hash of the bytes: first 8 bytes of SHA-256 as a big-endian long, never 0. */
fun hash64(b: ByteArray): Long {
    val digest = MessageDigest.getInstance("SHA-256").digest(b)
    var result = 0L
    for (i in 0 until 8) result = (result shl 8) or (digest[i].toLong() and 0xFF)
    return if (result == 0L) 1L else result
}

/** Deflate preset dictionaries hold at most 32 KiB: the LAST [DICT_SIZE] bytes. */
private fun dictTail(b: ByteArray): ByteArray =
    if (b.size <= DICT_SIZE) b else b.copyOfRange(b.size - DICT_SIZE, b.size)

private fun deflate(value: ByteArray, dict: ByteArray): ByteArray {
    val def = Deflater(6, true)
    try {
        if (dict.isNotEmpty()) def.setDictionary(dict)
        def.setInput(value)
        def.finish()
        val buf = ByteArrayOutputStream(maxOf(64, value.size / 2))
        val chunk = ByteArray(8192)
        while (!def.finished()) {
            val n = def.deflate(chunk)
            if (n > 0) buf.write(chunk, 0, n)
        }
        return buf.toByteArray()
    } finally {
        def.end()
    }
}

/** Keyed byte arrays, latest wins. The sender compresses each version using the previous one as deflate dictionary. */
class BlobSender(private val staticDictionary: ByteArray, private val memoryLimit: Long = 64L * 1024 * 1024) {
    // Last value per key in access order; evicted keys must always be sent with the static dictionary.
    private val last = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private val evicted = HashSet<String>()
    private var totalSize = 0L

    val rememberedBytes: Long get() = totalSize

    /** Null when the content is the same as the last version sent for this key. */
    fun encode(key: String, value: ByteArray): ByteArray? {
        val prev = last[key]
        if (prev != null && prev.contentEquals(value)) return null
        val dict: ByteArray
        val dictHash: Long
        if (prev != null) {
            dict = dictTail(prev)
            dictHash = hash64(prev)
        } else {
            dict = dictTail(staticDictionary)
            dictHash = 0L
        }
        evicted.remove(key)
        val compressed = deflate(value, dict)
        val out = ByteOut(compressed.size + key.length + 64)
        out.utf(key)
        out.long8(hash64(value))
        out.long8(dictHash)
        out.varInt(value.size)
        out.raw(compressed)
        remember(key, value)
        return out.toByteArray()
    }

    /**
     * The receiver could not decode this key: forget it, so the next encode is complete.
     * Returns the last value so the caller can send it again, or null.
     */
    fun forget(key: String): ByteArray? {
        val v = last.remove(key) ?: return null
        totalSize -= v.size
        return v
    }

    fun clear() {
        last.clear()
        evicted.clear()
        totalSize = 0L
    }

    private fun remember(key: String, value: ByteArray) {
        last.put(key, value)?.let { totalSize -= it.size }
        totalSize += value.size
        val it = last.entries.iterator()
        while (totalSize > memoryLimit && it.hasNext()) {
            val e = it.next()
            totalSize -= e.value.size
            evicted.add(e.key)
            it.remove()
        }
    }
}

sealed interface BlobResult {
    data class Ok(val key: String, val value: ByteArray) : BlobResult
    data class NeedFull(val key: String) : BlobResult
}

class BlobReceiver(private val staticDictionary: ByteArray, private val maxValue: Int = 64 * 1024 * 1024) {
    // The receiver keeps the last value per key without limit.
    private val last = HashMap<String, ByteArray>()

    fun decode(message: ByteArray): BlobResult {
        val ins = ByteIn(message)
        val key = ins.utf()
        val contentHash = ins.long8()
        val dictHash = ins.long8()
        val rawLen = ins.varInt()
        if (rawLen > maxValue) throw WireException("declared value $rawLen above limit $maxValue")
        val compressed = ins.rest()
        val dict: ByteArray?
        if (dictHash == 0L) {
            dict = dictTail(staticDictionary)
        } else {
            val stored = last[key]
            if (stored == null || hash64(stored) != dictHash) return BlobResult.NeedFull(key)
            dict = dictTail(stored)
        }
        val value = try {
            inflate(compressed, dict, rawLen)
        } catch (e: DataFormatException) {
            return BlobResult.NeedFull(key)
        } ?: return BlobResult.NeedFull(key)
        if (hash64(value) != contentHash) return BlobResult.NeedFull(key)
        last[key] = value
        return BlobResult.Ok(key, value)
    }

    fun clear() {
        last.clear()
    }

    /** Inflates to exactly rawLen bytes, or null when the stream is not exactly that. */
    private fun inflate(compressed: ByteArray, dict: ByteArray?, rawLen: Int): ByteArray? {
        val inf = Inflater(true)
        try {
            if (dict != null && dict.isNotEmpty()) inf.setDictionary(dict)
            inf.setInput(compressed)
            if (rawLen == 0) {
                val probe = ByteArray(1)
                val n = inf.inflate(probe)
                if (n != 0 || !inf.finished() || inf.remaining > 0) return null
                return ByteArray(0)
            }
            val out = ByteArray(rawLen)
            var n = 0
            while (n < rawLen) {
                val got = inf.inflate(out, n, rawLen - n)
                if (got == 0) {
                    if (inf.finished() || inf.needsInput() || inf.needsDictionary()) break
                }
                n += got
            }
            if (n != rawLen || !inf.finished() || inf.remaining > 0) return null
            return out
        } finally {
            inf.end()
        }
    }
}
