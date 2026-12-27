// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import com.google.gson.JsonElement
import java.io.EOFException
import java.io.InputStream

// What newer Java (and Gson) versions have and those of Minecraft 1.16 do not.

/** The first [limit] bytes, or fewer when the stream ends before. */
fun InputStream.readUpTo(limit: Int): ByteArray {
    val out = ByteArray(limit)
    var size = 0
    while (size < limit) {
        val n = read(out, size, limit - size)
        if (n < 0) break
        size += n
    }
    return out.copyOf(size)
}

/** Skips exactly [count] bytes; fails when the stream ends before. */
fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val n = skip(left)
        if (n > 0) {
            left -= n
        } else {
            if (read() < 0) throw EOFException()
            left--
        }
    }
}

/** Parses [text] as JSON. */
fun parseJson(text: String): JsonElement =
    //? if >=1.18 {
    com.google.gson.JsonParser.parseString(text)
    //?} else
    /*com.google.gson.JsonParser().parse(text)*/
