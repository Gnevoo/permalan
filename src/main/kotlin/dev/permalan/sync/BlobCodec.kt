// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Raw-deflate (no zlib/gzip header) codec for loose-file blobs stored with ItemRef.enc = "deflate". */
internal object BlobCodec {
    const val ENC_DEFLATE = "deflate"

    fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(bytes.size.coerceAtLeast(64))
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    fun inflate(bytes: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(bytes.size.coerceAtLeast(64))
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n > 0) {
                    out.write(buf, 0, n)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    throw IllegalStateException("Truncated deflate blob")
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /** Returns the plain content of a stored blob according to [enc]. */
    fun decode(enc: String?, stored: ByteArray): ByteArray = when (enc) {
        null -> stored
        ENC_DEFLATE -> inflate(stored)
        else -> throw IllegalStateException("Unsupported blob encoding '$enc'")
    }
}
