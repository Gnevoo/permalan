package dev.permalan.handoff

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Message framing for PermaLAN's `permalan:link` channel. First byte is the message type. */
object LinkMessages {
    const val REPORT = 1
    const val STATUS = 2

    fun frame(type: Int, body: ByteArray): ByteArray {
        val out = ByteArray(1 + body.size)
        out[0] = type.toByte()
        System.arraycopy(body, 0, out, 1, body.size)
        return out
    }
}

/** Host -> guest announcement of who currently hosts and who is next in line. */
data class SuccessorStatus(val host: String, val next: String?) {
    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF(host)
            out.writeUTF(next ?: "")
        }
        return bytes.toByteArray()
    }

    companion object {
        private const val MAX_ENCODED_BYTES = 256

        /** Returns null for malformed, truncated or oversized input; never throws. */
        fun decode(data: ByteArray): SuccessorStatus? {
            if (data.size > MAX_ENCODED_BYTES) return null
            return try {
                DataInputStream(ByteArrayInputStream(data)).use { input ->
                    val host = input.readUTF()
                    val nextRaw = input.readUTF()
                    if (host.isEmpty()) {
                        null
                    } else {
                        SuccessorStatus(host, nextRaw.ifEmpty { null })
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
