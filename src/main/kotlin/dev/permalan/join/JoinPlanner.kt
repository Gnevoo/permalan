// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import dev.hopline.p2p.P2pSignal

sealed class JoinDecision {
    data class Connect(val holderName: String, val transports: List<Transport>) : JoinDecision() // ordered best first
    object Host : JoinDecision()                    // Absent, Idle, Expired
    data class WaitHandoff(val toName: String?) : JoinDecision()
    /** noRoutes: the host has been HOSTING for a while but published no way to connect (world not opened to LAN). */
    data class WaitHost(
        val holderName: String,
        val noRoutes: Boolean = false,
        val startPhase: String? = null,
        val startProgress: Int? = null,
    ) : JoinDecision()  // Alive STARTING, or HOSTING without transports yet
    data class HostedBySelf(val lease: Lease) : JoinDecision()   // Alive and ours (stale own lease)
    /** Another PC hosts with our own id. Joining is impossible: the game drops the first of two equal players. */
    data class SameIdentity(val holderName: String) : JoinDecision()
}

object JoinPlanner {
    val PREFERENCE = listOf("p2p", "upnp", "tailscale", "lan")

    /** Drops transports of unknown types (e.g. ones older versions published); they are never dialed. */
    fun supported(transports: List<Transport>): List<Transport> =
        transports.filter { it.type in PREFERENCE }

    /** Transport types a guest can reach the host with without P2P (LAN, tailscale, router port mapping). */
    val DIRECT_TRANSPORT_TYPES = setOf("lan", "tailscale", "upnp")

    /** How long to keep waiting for the host to publish its "p2p" transport after it started hosting. */
    const val P2P_PUBLISH_GRACE_MILLIS = 45_000L

    fun decide(status: LeaseStatus, self: Holder, nowMillis: Long = System.currentTimeMillis()): JoinDecision = when (status) {
        is LeaseStatus.Absent,
        is LeaseStatus.Idle,
        is LeaseStatus.Expired,
        -> JoinDecision.Host

        is LeaseStatus.Handoff -> JoinDecision.WaitHandoff(status.lease.handoffTo?.name)

        is LeaseStatus.Alive -> {
            val lease = status.lease
            val holder = lease.holder
            val transports = supported(lease.transports)
            if (self.isSameAs(holder)) {
                JoinDecision.HostedBySelf(lease)
            } else if (lease.state == LeaseState.HOSTING && lease.startPhase == LeaseManager.PHASE_CLOSING) {
                // The host stopped serving and is uploading the world before releasing (B46): its old
                // transports lead to a server that is gone, so wait instead of connecting.
                JoinDecision.WaitHost(holder?.name ?: "?", startPhase = lease.startPhase, startProgress = lease.startProgress)
            } else if (self.sharesIdWith(holder)) {
                JoinDecision.SameIdentity(holder?.name ?: "?")
            } else if (lease.state == LeaseState.STARTING || transports.isEmpty()) {
                val noRoutes = lease.state == LeaseState.HOSTING && transports.isEmpty() &&
                    lease.hostingSinceMillis != null && nowMillis - lease.hostingSinceMillis >= P2P_PUBLISH_GRACE_MILLIS
                JoinDecision.WaitHost(holder?.name ?: "?", noRoutes, lease.startPhase, lease.startProgress)
            } else if (
                lease.state == LeaseState.HOSTING &&
                lease.hostingSinceMillis != null &&
                transports.none { it.type == P2pSignal.TRANSPORT_TYPE } &&
                transports.none { it.type in DIRECT_TRANSPORT_TYPES } &&
                nowMillis - lease.hostingSinceMillis < P2P_PUBLISH_GRACE_MILLIS
            ) {
                // Host just opened the world and only offers indirect routes: the P2P transport is published a few seconds later.
                JoinDecision.WaitHost(holder?.name ?: "?", startPhase = lease.startPhase, startProgress = lease.startProgress)
            } else {
                JoinDecision.Connect(
                    holderName = holder?.name ?: "?",
                    transports = order(transports),
                )
            }
        }
    }

    fun order(transports: List<Transport>): List<Transport> = transports.sortedBy { transport ->
        val idx = PREFERENCE.indexOf(transport.type)
        if (idx >= 0) idx else PREFERENCE.size
    }
}
