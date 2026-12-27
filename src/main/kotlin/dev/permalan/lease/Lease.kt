// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.lease

import com.google.gson.Gson
import dev.hopline.util.Json

/** [pc] tells apart two PCs that play with the same [id]; null in leases written by 1.3.11 and older. */
data class Holder(val id: String, val name: String, val pc: String? = null) {
    /** The same player on the same PC: only then is a lease "ours", for example one left behind by a crash. */
    fun isSameAs(other: Holder?): Boolean = other != null && id == other.id && pc == other.pc

    /** Somebody else playing with our id: the same name on an offline launcher, or a shared account. */
    fun sharesIdWith(other: Holder?): Boolean = other != null && id == other.id && pc != other.pc
}

/** Hopline's transport entry; same JSON field names, so leases are unchanged. */
typealias Transport = dev.hopline.transport.Transport

enum class LeaseState { HOSTING, STARTING, HANDOFF, IDLE }

data class Lease(
    val epoch: Long,
    val head: String?,                 // path of the newest manifest, null before the first upload
    val holder: Holder?,
    val state: LeaseState,
    val handoffTo: Holder?,
    val transports: List<Transport>,
    val heartbeatMillis: Long,
    val modsHash: String,
    val mcVersion: String,
    val coordinator: String? = null,
    val hostingSinceMillis: Long? = null,   // when state became HOSTING (server clock); null on old leases
    val startPhase: String? = null,         // "downloading" | "confirming" | "opening" while the host starts, "closing" while a HOSTING host saves before leaving; null on old leases
    val startProgress: Int? = null,         // 0-100 while startPhase is "downloading", "closing" or null
)

object LeaseJson {
    private val gson: Gson = Json.compact

    fun toJson(l: Lease): ByteArray = gson.toJson(l).toByteArray(Charsets.UTF_8)

    fun fromJson(b: ByteArray): Lease = gson.fromJson(String(b, Charsets.UTF_8), Lease::class.java)
}
