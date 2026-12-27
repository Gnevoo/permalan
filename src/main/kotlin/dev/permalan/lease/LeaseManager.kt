// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.lease

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend

sealed class LeaseStatus {
    object Absent : LeaseStatus()
    data class Alive(val lease: Lease) : LeaseStatus()      // HOSTING or STARTING and heartbeat fresh
    data class Expired(val lease: Lease) : LeaseStatus()    // expired HOSTING, or expired HANDOFF
    data class Handoff(val lease: Lease) : LeaseStatus()    // HANDOFF and fresh
    data class Idle(val lease: Lease) : LeaseStatus()
}

sealed class AcquireResult {
    data class Acquired(val lease: Lease) : AcquireResult()
    data class HeldBy(val lease: Lease) : AcquireResult()
    object LostRace : AcquireResult()          // CAS conflict: someone wrote in between; caller may re-check status
}

class LeaseManager(
    private val backend: StorageBackend,
    private val leasePath: String,               // e.g. "<worldId>/lease.json"
    private val self: Holder,
    private val ttlMillis: Long = 120_000,
    private val clock: () -> Long = { backend.serverTimeMillis() },
) {
    private var heldLease: Lease? = null
    private var heldEtag: String? = null

    /** Written, but the answer never came: it may be there or not. */
    private var unanswered: Lease? = null

    val currentLease: Lease?
        get() = heldLease

    @Synchronized
    fun status(): LeaseStatus {
        val v = backend.readSmall(leasePath) ?: return LeaseStatus.Absent
        return classify(LeaseJson.fromJson(v.bytes))
    }

    @Synchronized
    fun tryAcquire(transports: List<Transport>, modsHash: String, mcVersion: String): AcquireResult =
        acquire(transports, LeaseState.HOSTING, modsHash, mcVersion)

    @Synchronized
    fun claimForStart(modsHash: String, mcVersion: String): AcquireResult =
        acquire(emptyList(), LeaseState.STARTING, modsHash, mcVersion)

    /**
     * At once and not only when the lease expires, for when it is known that the host of [vanished] will not come back
     * to it. Only as long as it is that same lease: a host that has started again meanwhile keeps its world.
     */
    @Synchronized
    fun takeOver(vanished: Lease, transports: List<Transport>, modsHash: String, mcVersion: String): AcquireResult =
        acquire(transports, LeaseState.HOSTING, modsHash, mcVersion, vanished)

    /** Keeps the world for this player, who cannot open it yet, until [takeOver]. Again now and then, or it expires. */
    @Synchronized
    fun reserve(vanished: Lease, modsHash: String, mcVersion: String): AcquireResult =
        acquire(emptyList(), LeaseState.STARTING, modsHash, mcVersion, vanished, PHASE_OPENING)

    /**
     * Only a world that nobody has: not this player on another computer either, nor one that is being handed to them.
     * [again]: the epoch of a claim made here before that could not be given back.
     */
    @Synchronized
    fun claimUnused(again: Long?, modsHash: String, mcVersion: String): AcquireResult =
        acquire(emptyList(), LeaseState.STARTING, modsHash, mcVersion, unusedBut = again ?: NO_EPOCH)

    private fun acquire(
        transports: List<Transport>,
        state: LeaseState,
        modsHash: String,
        mcVersion: String,
        vanished: Lease? = null,
        startPhase: String? = null,
        unusedBut: Long? = null,
    ): AcquireResult {
        val now = clock()
        val v = backend.readSmall(leasePath)
        if (v == null) {
            val lease = Lease(
                epoch = 1,
                head = null,
                holder = self,
                state = state,
                handoffTo = null,
                transports = transports,
                heartbeatMillis = now,
                modsHash = modsHash,
                mcVersion = mcVersion,
                hostingSinceMillis = if (state == LeaseState.HOSTING) now else null,
                startPhase = startPhase,
                startProgress = null,
            )
            return take(lease, null)
        }
        val current = LeaseJson.fromJson(v.bytes)
        val status = classify(current)
        val mine = current.holder?.id == self.id
        val allowed = if (unusedBut != null) {
            status is LeaseStatus.Idle || status is LeaseStatus.Expired || mine && current.epoch == unusedBut
        } else mine || when {
            vanished != null ->
                current.epoch == vanished.epoch && current.holder?.id == vanished.holder?.id && status !is LeaseStatus.Idle &&
                    !(status is LeaseStatus.Alive && current.startPhase == PHASE_CLOSING)
            status is LeaseStatus.Handoff -> current.handoffTo?.id == self.id
            else -> status is LeaseStatus.Idle || status is LeaseStatus.Expired
        }
        if (!allowed) return AcquireResult.HeldBy(current)

        val next = current.copy(
            epoch = current.epoch + 1,
            head = current.head,
            holder = self,
            state = state,
            handoffTo = null,
            transports = transports,
            heartbeatMillis = now,
            modsHash = modsHash,
            mcVersion = mcVersion,
            hostingSinceMillis = if (state == LeaseState.HOSTING) now else current.hostingSinceMillis,
            startPhase = startPhase,
            startProgress = null,
        )
        return take(next, v.etag)
    }

    private fun take(next: Lease, etag: String?): AcquireResult {
        unanswered = next
        if (writeCas(next, etag)) return AcquireResult.Acquired(next)
        forget()
        return AcquireResult.LostRace
    }

    @Synchronized
    fun heartbeat(transports: List<Transport>? = null): Boolean = withHeldLease { current, etag ->
        val keepPhase = current.state != LeaseState.HOSTING || current.startPhase == PHASE_CLOSING
        val next = current.copy(
            heartbeatMillis = clock(),
            transports = transports ?: current.transports,
            startPhase = if (keepPhase) current.startPhase else null,
            startProgress = if (keepPhase) current.startProgress else null,
        )
        writeCas(next, etag)
    }

    /**
     * Publishes how far the caller's claimed start is (downloading / confirming / opening), refreshing the
     * heartbeat at the same time. Returns false when the lease is no longer held by this manager.
     */
    @Synchronized
    fun setStartPhase(phase: String?, progress: Int?): Boolean = withHeldLease { current, etag ->
        val next = current.copy(
            startPhase = phase,
            startProgress = progress?.coerceIn(0, 100),
            heartbeatMillis = clock(),
        )
        writeCas(next, etag)
    }

    /** Null: there is nothing to download any more, as before the first upload. */
    @Synchronized
    fun commitHead(newHead: String?): Boolean = withHeldLease { current, etag ->
        writeCas(current.copy(head = newHead, heartbeatMillis = clock()), etag)
    }

    @Synchronized
    fun release(handoffTo: Holder? = null): Boolean = withHeldLease { current, etag ->
        val next = current.copy(
            state = if (handoffTo != null) LeaseState.HANDOFF else LeaseState.IDLE,
            handoffTo = handoffTo,
            heartbeatMillis = clock(),
            startPhase = null,
            startProgress = null,
        )
        when (backend.writeIfMatch(leasePath, LeaseJson.toJson(next), etag)) {
            is CasResult.Ok -> {
                forget()
                true
            }
            is CasResult.Conflict -> false
        }
    }

    /**
     * Reads the lease and runs [update] with it and its etag only while this manager still holds it
     * (same epoch and holder); otherwise forgets the held lease and returns false. Call under the monitor.
     * A lease that was taken without ever hearing so is held as well.
     */
    private inline fun withHeldLease(update: (current: Lease, etag: String) -> Boolean): Boolean {
        val held = heldLease
        val taken = unanswered
        if (held == null && taken == null) return false
        val v = backend.readSmall(leasePath)
        if (v == null) {
            forget()
            return false
        }
        val current = LeaseJson.fromJson(v.bytes)
        if (current != taken && (current.epoch != held?.epoch || current.holder?.id != self.id)) {
            forget()
            return false
        }
        return update(current, v.etag)
    }

    private fun writeCas(next: Lease, expectedEtag: String?): Boolean {
        return when (val r = backend.writeIfMatch(leasePath, LeaseJson.toJson(next), expectedEtag)) {
            is CasResult.Ok -> {
                heldLease = next
                heldEtag = r.etag
                unanswered = null
                true
            }
            is CasResult.Conflict -> {
                // A retried write whose first attempt landed (response lost) reports Conflict
                // against our own data: accept it if the stored lease is exactly what we wrote.
                val stored = try { backend.readSmall(leasePath) } catch (_: Exception) { null }
                if (stored != null && runCatching { LeaseJson.fromJson(stored.bytes) }.getOrNull() == next) {
                    heldLease = next
                    heldEtag = stored.etag
                    unanswered = null
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun classify(lease: Lease): LeaseStatus {
        val fresh = clock() - lease.heartbeatMillis <= ttlMillis
        return when (lease.state) {
            LeaseState.HOSTING, LeaseState.STARTING -> if (fresh) LeaseStatus.Alive(lease) else LeaseStatus.Expired(lease)
            LeaseState.HANDOFF -> if (fresh) LeaseStatus.Handoff(lease) else LeaseStatus.Expired(lease)
            LeaseState.IDLE -> LeaseStatus.Idle(lease)
        }
    }

    private fun forget() {
        heldLease = null
        heldEtag = null
        unanswered = null
    }

    companion object {
        private const val NO_EPOCH = -1L

        /**
         * startPhase of a HOSTING lease whose host has stopped serving and is uploading the world before
         * releasing; startProgress = upload percent.
         */
        const val PHASE_CLOSING = "closing"

        /** startPhase of a STARTING lease whose holder has the world and is opening it. */
        const val PHASE_OPENING = "opening"
    }
}
