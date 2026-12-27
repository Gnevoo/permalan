// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.replica.ByteOut
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Message framing for PermaLAN's `permalan:link` channel. First byte is the message type. */
object LinkMessages {
    const val REPORT = 1
    const val STATUS = 2

    /** Pieces of the replica's messages, both ways: session (1 byte), fragment. */
    const val DATA = 3

    /** Bytes of [DATA] received so far, both ways: session (1 byte), total (8 bytes). */
    const val ACK = 4

    /** Host -> successor: [Offer]. */
    const val OFFER = 5

    /** Host -> the other guests: [NextHost], who is about to take over. */
    const val NEXT = 6

    /** Host -> everybody: the world is open at the next host from now on. */
    const val SWITCH = 7

    /** Host -> everybody: forget [OFFER] or [NEXT]. */
    const val CANCEL = 8

    /** Successor -> host: it cannot keep the copy. Session (1 byte), reason. */
    const val GIVE_UP = 9

    /** Guest -> host, once after joining: [HostMods.encode]. */
    const val MODS = 10

    /** Host -> everybody: the world stands still from now on (1) or goes on after all (0). */
    const val HOLD = 11

    /** Guest -> next host, once after joining: [Between.Spot]. */
    const val SPOT = 12

    /** Host -> everybody, twice a second: it is there. 1 if the next host could go on right now, and its id. */
    const val ALIVE = 13

    /** Host -> everybody, when it changes: [HandoffOverview]. */
    const val OVERVIEW = 14

    /** Successor -> host, while it downloads the base copy: session (1 byte), per cent (1 byte). */
    const val DOWNLOADED = 15

    /** Reason of a [GIVE_UP]: a copy of the world does not fit on its disk. */
    const val NO_ROOM = "no room"

    /** Reason of a [GIVE_UP] after which it may get a new copy at once. */
    const val HOST_IS_BACK = "the host is back"

    fun data(session: Int, fragment: ByteArray): ByteArray =
        ByteOut(fragment.size + 2).u8(DATA).u8(session).raw(fragment).toByteArray()

    fun ack(session: Int, total: Long): ByteArray = ByteOut(10).u8(ACK).u8(session).long8(total).toByteArray()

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
