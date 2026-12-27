// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.util.Json
import dev.permalan.lease.Holder
import dev.permalan.lease.Transport
import dev.permalan.replica.ByteIn
import dev.permalan.replica.ByteOut

/** Host -> successor: start keeping a copy of this world, from what the cloud has at [head]. */
data class Offer(val session: Int, val cloudId: String, val head: String, val worldName: String) {
    fun encode(): ByteArray = ByteOut().varInt(session).utf(cloudId).utf(head).utf(worldName).toByteArray()

    companion object {
        fun decode(data: ByteArray): Offer = ByteIn(data).run { Offer(varInt(), utf(), utf(), utf()) }
    }
}

/** Who the next host is and how to reach it. */
data class NextHost(val holder: Holder, val transports: List<Transport>) {
    fun encode(): ByteArray =
        ByteOut().utf(holder.id).utf(holder.name).utf(Json.default.toJson(transports)).toByteArray()

    companion object {
        fun decode(input: ByteIn): NextHost {
            val holder = Holder(input.utf(), input.utf())
            return NextHost(holder, Json.default.fromJson(input.utf(), Array<Transport>::class.java).toList())
        }
    }
}
