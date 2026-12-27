// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import com.google.gson.Gson
import dev.permalan.cloud.StorageBackend
import dev.permalan.config.CloudAccount
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import java.nio.file.Files
import java.nio.file.Path

/** B49: decisions behind "Stop being permanent" / "Remove this world from my list". Pure, testable. */
object StopPermanence {
    sealed class Availability {
        /** Nobody hosts: may proceed. [cloudHead] = lease head (null = nothing ever uploaded). */
        data class Ok(val cloudHead: String?) : Availability()
        object HostingHere : Availability()                    // this PC hosts the world right now
        data class HostedBy(val name: String) : Availability() // another live holder (HOSTING or STARTING)
        object HandoffInProgress : Availability()              // lease in HANDOFF and alive
    }

    enum class Freshness { NO_CLOUD_COPY, UP_TO_DATE, CLOUD_NEWER }

    /**
     * In place of the newest manifest, in the lease of a world whose cloud copy has been deleted. Without it the world
     * would look as if it had never been uploaded, and a friend who once hosted it would fill the cloud with their old
     * copy again. Versions that do not know it look for that manifest, find none, and stop.
     */
    fun deletedHead(cloudId: String): String = "worlds/$cloudId/deleted"

    fun headOf(status: LeaseStatus): String? = when (status) {
        is LeaseStatus.Absent -> null
        is LeaseStatus.Alive -> status.lease.head
        is LeaseStatus.Expired -> status.lease.head
        is LeaseStatus.Handoff -> status.lease.head
        is LeaseStatus.Idle -> status.lease.head
    }

    fun isDeleted(head: String?): Boolean = head != null && head.endsWith("/deleted")

    private val gson = Gson()
    private val CLOUD_ID = Regex("^[A-Za-z0-9_-]+$")

    private data class CachedState(val lastHead: String? = null)

    /**
     * Whether "Stop being permanent" may proceed. [hostingHere] means this PC is hosting the world right
     * now; otherwise [status] is the cloud lease's state. Same lease-head extraction as JoinFlow.
     */
    fun availability(status: LeaseStatus, selfId: String, hostingHere: Boolean): Availability {
        if (hostingHere) return Availability.HostingHere
        return when (status) {
            is LeaseStatus.Alive -> {
                val lease = status.lease
                when {
                    lease.state == LeaseState.HANDOFF -> Availability.HandoffInProgress
                    lease.holder?.id == selfId -> Availability.HostingHere
                    else -> Availability.HostedBy(lease.holder?.name ?: "?")
                }
            }
            is LeaseStatus.Handoff -> Availability.HandoffInProgress
            is LeaseStatus.Absent -> Availability.Ok(null)
            is LeaseStatus.Expired -> Availability.Ok(status.lease.head.takeUnless(::isDeleted))
            is LeaseStatus.Idle -> Availability.Ok(status.lease.head.takeUnless(::isDeleted))
        }
    }

    fun freshness(cloudHead: String?, localHead: String?): Freshness = when {
        cloudHead == null -> Freshness.NO_CLOUD_COPY
        cloudHead == localHead -> Freshness.UP_TO_DATE
        else -> Freshness.CLOUD_NEWER
    }

    /** The manifest this PC last synced, from the world cache's `state.json`, or null if missing/unreadable. */
    fun localHead(cacheDir: Path): String? {
        val stateFile = cacheDir.resolve("state.json")
        if (!Files.isRegularFile(stateFile)) return null
        return try {
            gson.fromJson(Files.readString(stateFile, Charsets.UTF_8), CachedState::class.java)?.lastHead
        } catch (_: Exception) {
            null
        }
    }

    /** The folder a joined world is downloaded to. Do not change it: [wasDownloaded] recognises those worlds by it. */
    fun downloadedLevelId(safeName: String, cloudId: String): String = "PermaLAN-$safeName-${cloudId.take(8)}"

    /**
     * Whether this PC got the world by joining it, for worlds of which nothing better is known. Whoever creates a
     * permanent world keeps the folder it had, until it comes back from another host.
     */
    fun wasDownloaded(levelId: String, cloudId: String): Boolean =
        levelId.startsWith("PermaLAN-") && levelId.contains("-" + cloudId.take(8))

    /**
     * Whether the player may delete the cloud copy: only on the PC that created the world, with an account of its
     * own. Up to 1.3.7 a guest's account could be saved as its own (a folder shared through Google, or a world that
     * moved to another cloud), so the account alone does not prove whose world it is.
     */
    fun mayDeleteCloud(
        account: CloudAccount?,
        levelId: String,
        cloudId: String,
        createdHere: Boolean = !wasDownloaded(levelId, cloudId),
    ): Boolean = account?.isOwn == true && createdHere

    /**
     * Deletes every file under `worlds/<cloudId>` on [backend] but `lease.json`, which says that the world is gone
     * ([deletedHead]). Returns how many files were deleted. Exceptions
     * propagate to the caller; [cloudId] must be a single safe path segment. [onProgress]: files deleted, files in all.
     */
    fun deleteCloudCopy(backend: StorageBackend, cloudId: String, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int {
        require(CLOUD_ID.matches(cloudId)) { "invalid cloudId: $cloudId" }
        val root = "worlds/$cloudId"
        val leasePath = "$root/lease.json"
        // `list` is recursive in every backend, but its prefix is textual: keep only files inside this world.
        val files = backend.list(root)
            .map { it.path }
            .filter { it.startsWith("$root/") && it != leasePath }
            .sorted()
        var deleted = 0
        for (path in files) {
            backend.delete(path)
            deleted++
            onProgress(deleted, files.size)
        }
        return deleted
    }
}
