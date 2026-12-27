// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.lease

import com.google.gson.Gson
import dev.hopline.util.Json

data class Holder(val id: String, val name: String)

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
