// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import com.google.gson.Gson
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.hopline.util.Json
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import java.security.SecureRandom
import java.util.Locale

data class HandoffEntry(
    val id: String,
    val name: String,
    val t: Long,
    val rnd: Long,
)

sealed class HandoffStatus {
    data class WaitingRelease(val hostName: String? = null) : HandoffStatus()
    data class Rejoining(val hostName: String? = null) : HandoffStatus()
    data class HostSaving(val hostName: String?, val progress: Int?) : HandoffStatus()
    object Collecting : HandoffStatus()
    object YouHost : HandoffStatus()
    data class WaitingHost(val hostName: String) : HandoffStatus()
}

sealed class HandoffOutcome {
    object HandedOff : HandoffOutcome()
    object Cancelled : HandoffOutcome()
    data class Failed(val reason: String) : HandoffOutcome()
}

object HandoffElection {
    const val POLL_INTERVAL_MS = 2_000L
    const val REJOIN_FIRST_DELAY_MS = 4_000L
    const val REJOIN_RETRY_MS = 10_000L
    const val RELEASE_WAIT_TIMEOUT_MS = 150_000L
    const val COLLECTION_WINDOW_MS = 8_000L
    const val HOST_TAKEOVER_TIMEOUT_MS = 90_000L
    const val MAX_ENTRY_AGE_MS = 5 * 60_000L
    const val CLEANUP_MAX_AGE_MS = 10 * 60_000L

    private val gson: Gson = Json.compact
    private val random = SecureRandom()

    // Test-only overrides for the wait timings below; production leaves them null.
    internal @Volatile var pollIntervalOverrideMs: Long? = null
    internal @Volatile var rejoinFirstDelayOverrideMs: Long? = null
    internal @Volatile var rejoinRetryOverrideMs: Long? = null
    internal @Volatile var collectionWindowOverrideMs: Long? = null

    private val pollIntervalMs: Long get() = pollIntervalOverrideMs ?: POLL_INTERVAL_MS
    private val rejoinFirstDelayMs: Long get() = rejoinFirstDelayOverrideMs ?: REJOIN_FIRST_DELAY_MS
    private val rejoinRetryMs: Long get() = rejoinRetryOverrideMs ?: REJOIN_RETRY_MS
    private val collectionWindowMs: Long get() = collectionWindowOverrideMs ?: COLLECTION_WINDOW_MS

    private data class Payload(
        val name: String? = null,
        val t: Long? = null,
        val rnd: Long? = null,
    )

    fun handoffPrefix(cloudId: String): String = "worlds/$cloudId/handoff/"

    fun entryPath(cloudId: String, selfId: String): String = "${handoffPrefix(cloudId)}$selfId.json"

    fun filterFreshEntries(
        entries: List<HandoffEntry>,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_ENTRY_AGE_MS,
    ): List<HandoffEntry> = entries.filter { entry ->
        nowMillis - entry.t <= maxAgeMillis
    }

    fun orderCandidates(
        entries: List<HandoffEntry>,
        priorityHosts: List<String>,
        excludedNames: Set<String> = emptySet(),
    ): List<HandoffEntry> {
        val excludedLower = excludedNames.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val priorityRank = HashMap<String, Int>()
        priorityHosts.forEachIndexed { index, raw ->
            val key = raw.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty() && !priorityRank.containsKey(key)) {
                priorityRank[key] = index
            }
        }
        return entries
            .filter { it.name.trim().lowercase(Locale.ROOT) !in excludedLower }
            .sortedWith(
                compareBy<HandoffEntry> { entry ->
                    priorityRank[entry.name.trim().lowercase(Locale.ROOT)] ?: Int.MAX_VALUE
                }
                    .thenBy { it.rnd }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
                    .thenBy { it.id },
            )
    }

    fun selectCandidate(
        entries: List<HandoffEntry>,
        priorityHosts: List<String>,
        excludedNames: Set<String> = emptySet(),
    ): HandoffEntry? = orderCandidates(entries, priorityHosts, excludedNames).firstOrNull()

    fun encodePayload(name: String, t: Long, rnd: Long): ByteArray =
        gson.toJson(Payload(name = name, t = t, rnd = rnd)).toByteArray(Charsets.UTF_8)

    fun decodeEntry(id: String, bytes: ByteArray): HandoffEntry? {
        return try {
            val payload = gson.fromJson(String(bytes, Charsets.UTF_8), Payload::class.java) ?: return null
            val name = payload.name?.takeIf { it.isNotBlank() } ?: return null
            val t = payload.t ?: return null
            val rnd = payload.rnd ?: return null
            HandoffEntry(id = id, name = name, t = t, rnd = rnd)
        } catch (_: Exception) {
            null
        }
    }

    fun cleanupExpiredEntries(
        backend: StorageBackend,
        cloudId: String,
        nowMillis: Long = backend.serverTimeMillis(),
        maxAgeMillis: Long = CLEANUP_MAX_AGE_MS,
    ) {
        val prefix = handoffPrefix(cloudId)
        val files = backend.list(prefix)
        for (file in files) {
            if (!file.path.endsWith(".json")) continue
            val id = file.path.substringAfterLast('/').removeSuffix(".json")
            val versioned = try {
                backend.readSmall(file.path)
            } catch (_: Exception) {
                null
            } ?: continue
            val entry = decodeEntry(id, versioned.bytes)
            if (entry == null || nowMillis - entry.t > maxAgeMillis) {
                try {
                    backend.delete(file.path)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun deleteOwnEntry(backend: StorageBackend, cloudId: String, selfId: String) {
        try {
            backend.delete(entryPath(cloudId, selfId))
        } catch (_: Exception) {
        }
    }

    /** Shared state of one [run]: its inputs plus the mutable locals the steps update. */
    private class RunState(
        val backend: StorageBackend,
        val cloudId: String,
        val self: Holder,
        val leaseManager: LeaseManager,
        val isCancelled: () -> Boolean,
        val onStatus: (HandoffStatus) -> Unit,
        val onBecomeHost: (head: String?) -> Boolean,
        val onConnect: (hostId: String?, decision: JoinDecision.Connect) -> Boolean,
        val rejoinImmediately: Boolean,
    ) {
        var ownWritten = false
        var observedOldHolderId: String? = null
    }

    fun run(
        backend: StorageBackend,
        cloudId: String,
        self: Holder,
        oldHolderId: String?,
        isCancelled: () -> Boolean,
        onStatus: (HandoffStatus) -> Unit,
        onBecomeHost: (head: String?) -> Boolean,
        onConnect: (hostId: String?, decision: JoinDecision.Connect) -> Boolean,
        rejoinImmediately: Boolean = false,
    ): HandoffOutcome {
        val ownPath = entryPath(cloudId, self.id)
        val leaseManager = LeaseManager(backend, "worlds/$cloudId/lease.json", self)
        val s = RunState(backend, cloudId, self, leaseManager, isCancelled, onStatus, onBecomeHost, onConnect, rejoinImmediately)

        try {
            registerOwnEntry(s, ownPath)?.let { return it }
            if (isCancelled()) return HandoffOutcome.Cancelled

            awaitRelease(s, oldHolderId)?.let { return it }
            if (isCancelled()) return HandoffOutcome.Cancelled

            return runElection(s)
        } catch (_: InterruptedException) {
            return HandoffOutcome.Cancelled
        } catch (e: Exception) {
            if (isCancelled()) return HandoffOutcome.Cancelled
            return HandoffOutcome.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            if (s.ownWritten) {
                val wasInterrupted = Thread.interrupted()
                try {
                    deleteOwnEntry(backend, cloudId, self.id)
                } finally {
                    if (wasInterrupted) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
    }

    /** Step 1. Returns an outcome to end [run] with, or null to go on. */
    private fun registerOwnEntry(s: RunState, ownPath: String): HandoffOutcome? {
        // 1. Write worlds/<cloudId>/handoff/<selfId>.json = {name, t, rnd} (CAS create)
        val rnd = random.nextLong()
        val bytes = encodePayload(s.self.name, s.backend.serverTimeMillis(), rnd)
        when (s.backend.writeIfMatch(ownPath, bytes, null)) {
            is CasResult.Ok -> s.ownWritten = true
            is CasResult.Conflict -> {
                s.backend.delete(ownPath)
                when (s.backend.writeIfMatch(ownPath, bytes, null)) {
                    is CasResult.Ok -> s.ownWritten = true
                    is CasResult.Conflict -> return HandoffOutcome.Failed("Failed to register handoff entry")
                }
            }
        }
        return null
    }

    /** Step 2. Returns an outcome to end [run] with, or null to go on to the election. */
    private fun awaitRelease(s: RunState, oldHolderId: String?): HandoffOutcome? {
        // 2. Wait until the lease is not Alive with the old holder (poll every 2 s, max 150 s)
        var nextStatus: LeaseStatus? = s.leaseManager.status()
        val releasingHolderName = (nextStatus as? LeaseStatus.Alive)
            ?.lease?.holder?.name?.trim()?.takeIf { it.isNotEmpty() }
        // A guest that was only dropped goes straight to rejoining; no "finish saving" step.
        s.onStatus(
            if (s.rejoinImmediately) HandoffStatus.Rejoining(releasingHolderName)
            else HandoffStatus.WaitingRelease(releasingHolderName),
        )
        val releaseStartMs = System.currentTimeMillis()
        s.observedOldHolderId = oldHolderId
        var nextRejoinMs = releaseStartMs + (if (s.rejoinImmediately) 0L else rejoinFirstDelayMs)
        while (true) {
            if (s.isCancelled()) return HandoffOutcome.Cancelled
            val status = nextStatus ?: s.leaseManager.status()
            nextStatus = null
            if (status is LeaseStatus.Alive) {
                val holder = status.lease.holder
                if (s.observedOldHolderId == null) {
                    s.observedOldHolderId = holder?.id
                }
                if (holder?.id == s.self.id) return null // this player had it already, and could not open the world
                val stillOldHolder = holder != null && holder.id == s.observedOldHolderId
                if (!stillOldHolder) {
                    if (holder != null && holder.id != s.self.id && status.lease.transports.isNotEmpty()) {
                        if (connectToHolder(s, holder, status)) {
                            return HandoffOutcome.HandedOff
                        }
                    }
                    return null
                }
                if (status.lease.state == LeaseState.HOSTING && status.lease.startPhase == LeaseManager.PHASE_CLOSING) {
                    // The old host stopped serving and is uploading the world before releasing: wait for it
                    // instead of retrying P2P against a server that is gone. Alive means its heartbeat is
                    // fresh, so the wait is bounded by the lease's own TTL rather than the release timeout.
                    val savingHost = holder.name.trim().takeIf { it.isNotEmpty() }
                    s.onStatus(HandoffStatus.HostSaving(savingHost, status.lease.startProgress))
                    sleepInterruptibly(pollIntervalMs, s.isCancelled)
                    continue
                }
                val nowMs = System.currentTimeMillis()
                if (nowMs - releaseStartMs >= RELEASE_WAIT_TIMEOUT_MS) {
                    return HandoffOutcome.Failed("Timed out waiting for host release")
                }
                // The old holder is still hosting (e.g. we dropped, not the host): try to rejoin it directly.
                if (
                    holder.id != s.self.id &&
                    status.lease.state == LeaseState.HOSTING &&
                    status.lease.transports.isNotEmpty() &&
                    nowMs >= nextRejoinMs
                ) {
                    val hostName = holder.name.trim().takeIf { it.isNotEmpty() }
                    s.onStatus(HandoffStatus.Rejoining(hostName))
                    val ok = s.onConnect(
                        holder.id,
                        JoinDecision.Connect(
                            holderName = holder.name,
                            transports = JoinPlanner.order(status.lease.transports),
                        ),
                    )
                    if (ok) {
                        deleteOwnEntry(s.backend, s.cloudId, s.self.id)
                        s.ownWritten = false
                        return HandoffOutcome.HandedOff
                    }
                    s.onStatus(HandoffStatus.WaitingRelease(releasingHolderName))
                    nextRejoinMs = System.currentTimeMillis() + rejoinRetryMs
                }
                sleepInterruptibly(pollIntervalMs, s.isCancelled)
            } else {
                return null
            }
        }
    }

    /** Steps 3..6. Repeats the election until it ends in an outcome. */
    private fun runElection(s: RunState): HandoffOutcome {
        // 3..6 Election loop
        val excludedNames = HashSet<String>()
        while (true) {
            if (s.isCancelled()) return HandoffOutcome.Cancelled
            s.onStatus(HandoffStatus.Collecting)
            sleepInterruptibly(collectionWindowMs, s.isCancelled)
            if (s.isCancelled()) return HandoffOutcome.Cancelled

            val nowServerMs = s.backend.serverTimeMillis()
            val entries = readFreshEntries(s.backend, s.cloudId, nowServerMs)
            val settings = readSettingsForHandoff(s)
            val chosen = selectCandidate(entries, settings.priorityHosts, excludedNames)
                ?: return HandoffOutcome.Failed("No candidates remaining")

            if (chosen.id == s.self.id) {
                return hostAsChosen(s, nowServerMs)
            }

            awaitChosenHost(s, chosen)?.let { return it }

            // 6. Chosen one did not take the lease within 90 s: exclude and repeat step 3
            excludedNames.add(chosen.name)
        }
    }

    private fun readSettingsForHandoff(s: RunState): WorldSettings = try {
        WorldSettingsStore.read(s.backend, s.cloudId).first
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to read WorldSettings during handoff: {}", e.message)
        WorldSettings()
    }

    /** Step 4. */
    private fun hostAsChosen(s: RunState, nowServerMs: Long): HandoffOutcome {
        // 4. I am the chosen one: run Host path. If another player already holds the world (for
        // example one who joined from the server list meanwhile), join them without first saying
        // "you are the new host".
        val since = System.currentTimeMillis()
        var unreachable: String? = null
        // One that has gone again right after taking it keeps it for longer than one wait takes.
        while (System.currentTimeMillis() - since < RELEASE_WAIT_TIMEOUT_MS) {
            val before = try { s.leaseManager.status() } catch (e: Exception) { null }
            val holderNow = (before as? LeaseStatus.Alive)?.lease?.holder
            if (holderNow == null || holderNow.id == s.self.id || holderNow.id == s.observedOldHolderId) break
            PermaLan.LOG.info("Handoff: {} already took the host role; joining them", holderNow.name)
            awaitChosenHost(s, HandoffEntry(holderNow.id, holderNow.name, 0L, 0L))?.let { return it }
            unreachable = holderNow.id
        }
        s.onStatus(HandoffStatus.YouHost)
        val head = extractHead(s.leaseManager.status())
        deleteOwnEntry(s.backend, s.cloudId, s.self.id)
        s.ownWritten = false
        cleanupExpiredEntries(s.backend, s.cloudId, nowServerMs)
        val ok = s.onBecomeHost(head)
        if (ok) return HandoffOutcome.HandedOff
        if (s.isCancelled()) return HandoffOutcome.Cancelled
        // Someone else (for example a player joining from the server list) may have claimed the
        // world first: join them instead of ending on an error (B46).
        val after = try { s.leaseManager.status() } catch (e: Exception) { null }
        val other = (after as? LeaseStatus.Alive)?.lease?.holder
        if (other != null && other.id != s.self.id && other.id != unreachable) {
            PermaLan.LOG.info("Handoff: {} took the host role first; joining them instead", other.name)
            awaitChosenHost(s, HandoffEntry(other.id, other.name, 0L, 0L))?.let { return it }
        }
        PermaLan.LOG.warn("Handoff: could not host the world and no other host appeared")
        return HandoffOutcome.Failed("Failed to host world")
    }

    /** Step 5. Returns an outcome to end [run] with, or null when the chosen host never showed up. */
    private fun awaitChosenHost(s: RunState, chosen: HandoffEntry): HandoffOutcome? {
        // 5. Wait for chosen holder (or any new holder) to acquire lease & publish transports
        s.onStatus(HandoffStatus.WaitingHost(chosen.name))
        val firstMs = System.currentTimeMillis()
        var waitStartMs = firstMs
        var connected = false
        var seen = false
        while (System.currentTimeMillis() - waitStartMs < HOST_TAKEOVER_TIMEOUT_MS) {
            if (s.isCancelled()) return HandoffOutcome.Cancelled
            val status = s.leaseManager.status()
            if (status is LeaseStatus.Alive) {
                val holder = status.lease.holder
                val isNewHolder = holder != null && holder.id != s.observedOldHolderId && holder.id != s.self.id
                if (isNewHolder && status.lease.transports.isNotEmpty()) {
                    if (holder.id == chosen.id) seen = true
                    // Somebody took it before and may be gone. [chosen] cannot begin until that is certain.
                    else if (System.currentTimeMillis() - firstMs < RELEASE_WAIT_TIMEOUT_MS) waitStartMs = System.currentTimeMillis()
                    if (connectToHolder(s, holder, status)) {
                        connected = true
                        break
                    }
                }
            } else if (seen) {
                return null // it took the world and has gone again
            }
            sleepInterruptibly(pollIntervalMs, s.isCancelled)
        }
        if (connected) {
            return HandoffOutcome.HandedOff
        }
        if (s.isCancelled()) return HandoffOutcome.Cancelled
        return null
    }

    /**
     * The join block shared by steps 2 and 5: asks the caller to connect to [holder]. Returns what [RunState.onConnect]
     * returned. Our entry stays until [run] is over: if this one does not answer, somebody else has to be the host.
     */
    private fun connectToHolder(s: RunState, holder: Holder, status: LeaseStatus.Alive): Boolean {
        val decision = JoinDecision.Connect(
            holderName = holder.name,
            transports = JoinPlanner.order(status.lease.transports),
        )
        return s.onConnect(holder.id, decision)
    }

    private fun readFreshEntries(backend: StorageBackend, cloudId: String, nowMillis: Long): List<HandoffEntry> {
        val prefix = handoffPrefix(cloudId)
        val files = backend.list(prefix)
        val parsed = ArrayList<HandoffEntry>(files.size)
        for (file in files) {
            if (!file.path.endsWith(".json")) continue
            val id = file.path.substringAfterLast('/').removeSuffix(".json")
            if (id.isBlank()) continue
            val versioned = try {
                backend.readSmall(file.path)
            } catch (_: Exception) {
                null
            } ?: continue
            val entry = decodeEntry(id, versioned.bytes) ?: continue
            parsed.add(entry)
        }
        return filterFreshEntries(parsed, nowMillis)
    }

    private fun sleepInterruptibly(totalMillis: Long, isCancelled: () -> Boolean) {
        var remaining = totalMillis
        while (remaining > 0L) {
            if (isCancelled()) throw InterruptedException("Cancelled")
            val chunk = minOf(remaining, 250L)
            Thread.sleep(chunk)
            remaining -= chunk
        }
    }

    private fun extractHead(status: LeaseStatus): String? = when (status) {
        is LeaseStatus.Absent -> null
        is LeaseStatus.Alive -> status.lease.head
        is LeaseStatus.Expired -> status.lease.head
        is LeaseStatus.Handoff -> status.lease.head
        is LeaseStatus.Idle -> status.lease.head
    }
}
