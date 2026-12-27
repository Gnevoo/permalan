// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** What a guest tells the host about its computer; sent on joining and every 10 s. */
data class PeerReport(
    val protocol: Int,
    val modsHash: String,
    val cloudAccess: Boolean,
    val maxHeapMb: Int,
    val freeHeapMb: Int,
    val cores: Int,
    val direct: Boolean,
    /** A mod there does not allow for a copy: see [Reach]. */
    val noCopies: Boolean = false,
) {
    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(protocol)
            out.writeUTF(modsHash)
            out.writeBoolean(cloudAccess)
            out.writeInt(maxHeapMb)
            out.writeInt(freeHeapMb)
            out.writeInt(cores)
            out.writeBoolean(direct)
            out.writeBoolean(noCopies)
        }
        return bytes.toByteArray()
    }

    companion object {
        const val PROTOCOL = 1
        private const val MAX_ENCODED_BYTES = 1024
        private const val MAX_MODS_HASH_CHARS = 128

        /** Returns null for malformed, truncated or oversized input; never throws. */
        fun decode(data: ByteArray): PeerReport? {
            if (data.size > MAX_ENCODED_BYTES) return null
            return try {
                DataInputStream(ByteArrayInputStream(data)).use { input ->
                    val report = PeerReport(
                        protocol = input.readInt(),
                        modsHash = input.readUTF(),
                        cloudAccess = input.readBoolean(),
                        maxHeapMb = input.readInt(),
                        freeHeapMb = input.readInt(),
                        cores = input.readInt(),
                        direct = input.readBoolean(),
                        noCopies = input.readBoolean(),
                    )
                    if (report.protocol < 0 ||
                        report.modsHash.length > MAX_MODS_HASH_CHARS ||
                        report.maxHeapMb < 0 ||
                        report.freeHeapMb < 0 ||
                        report.cores < 0
                    ) {
                        null
                    } else {
                        report
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
