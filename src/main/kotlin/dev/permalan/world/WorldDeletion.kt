// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.StripedBackend
import dev.permalan.cloud.gboxes.BoxedDriveBackend
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import java.io.IOException
import java.nio.file.Path

/**
 * Deletes the cloud copy of a permanent world without leaving anybody with half of it. First this player takes the
 * world, as if to host it; then it is marked as deleted, so that nobody can open it any more; only then do the files go.
 * The mark stays. After a failure it can be tried again, also much later. Worker thread.
 */
class WorldDeletion(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val self: Holder,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val leasePath = "$ROOT$cloudId/lease.json"
    private val lease = LeaseManager(backend, leasePath, self)

    /** Of an attempt that failed and could not even give the world back. */
    private var claimedEpoch: Long? = null

    /** Whether nobody is in the world. [inUse]: it is open on this computer. */
    fun availability(inUse: Boolean): StopPermanence.Availability {
        if (inUse) return StopPermanence.Availability.HostingHere
        (backend as? StripedBackend)?.run {
            recheckRedirect()
            reload() // another host may have added a cloud since this game was started
        }
        val status = lease.status()
        val alive = (status as? LeaseStatus.Alive)?.lease
        if (alive != null && alive.holder?.id == self.id && alive.epoch == claimedEpoch) {
            return StopPermanence.Availability.Ok(alive.head.takeUnless(StopPermanence::isDeleted))
        }
        return StopPermanence.availability(status, self.id, false)
    }

    /** Also true for what is left of a world that was deleted only in part, here or by hand. */
    fun hasCloudCopy(): Boolean {
        val status = lease.status()
        if (status !is LeaseStatus.Absent && !StopPermanence.isDeleted(StopPermanence.headOf(status))) return true
        return backend.list(ROOT + cloudId).any { it.path.startsWith("$ROOT$cloudId/") && it.path != leasePath }
    }

    /**
     * Returns [StopPermanence.Availability.Ok] once only the mark is left in the cloud, or who has the world instead.
     * [onProgress]: files deleted, files in all.
     */
    fun deleteCloudCopy(
        inUse: Boolean,
        modsHash: String,
        mcVersion: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): StopPermanence.Availability {
        val free = availability(inUse)
        if (free !is StopPermanence.Availability.Ok) return free
        val head = when (val claim = lease.claimUnused(claimedEpoch, modsHash, mcVersion)) {
            is AcquireResult.Acquired -> {
                claimedEpoch = claim.lease.epoch
                claim.lease.head
            }
            is AcquireResult.HeldBy -> return availability(false).takeIf { it !is StopPermanence.Availability.Ok } ?: throw IOException(TAKEN)
            is AcquireResult.LostRace -> throw IOException(TAKEN)
        }
        var deleted = 0
        try {
            // Whoever moves a world to another cloud has it until that is written down: now it is certain.
            if ((backend as? StripedBackend)?.isMovedAway() == true) throw IOException("The world has just been moved to another cloud")
            if (!lease.commitHead(StopPermanence.deletedHead(cloudId))) throw IOException(TAKEN)
            var beat = clock()
            StopPermanence.deleteCloudCopy(backend, cloudId) { done, all ->
                deleted = done
                onProgress(done, all)
                if (done < all && clock() - beat > BEAT_MILLIS) {
                    if (!lease.heartbeat()) throw IOException(TAKEN)
                    beat = clock()
                }
            }
        } catch (e: Exception) {
            // Nothing is missing yet: the world is as it was.
            if (deleted == 0) runCatching { lease.commitHead(head) }
            giveBack()
            throw e
        }
        giveBack()
        return StopPermanence.Availability.Ok(null)
    }

    /** Not being able to is no reason to fail: it expires by itself, and whoever takes it then finds the mark. */
    private fun giveBack() {
        if (runCatching { lease.release() }.getOrDefault(false)) claimedEpoch = null
    }

    /** Google Drive keeps a folder with empty boxes. Last of all: afterwards this cloud cannot even be asked any more. */
    fun tidy() {
        val main = (backend as? StripedBackend)?.mainBackend() ?: backend
        if (main !is BoxedDriveBackend) return
        runCatching { main.discard(leasePath) }.onFailure { PermaLan.LOG.warn("The empty folder of the deleted world stays in Google Drive: {}", it.toString()) }
    }

    companion object {
        private const val ROOT = "worlds/"
        private const val TAKEN = "Somebody else has just taken the world"

        /** The lease lasts two minutes, and one file can take a while. */
        private const val BEAT_MILLIS = 20_000L

        /** The folder of [levelId]. Never [savesDir] itself or anything outside it: it is about to be moved away. */
        fun worldFolder(savesDir: Path, levelId: String): Path {
            val saves = savesDir.toAbsolutePath().normalize()
            val folder = saves.resolve(levelId).normalize()
            require(levelId.isNotBlank() && folder.parent == saves) { "not the folder of a world: $levelId" }
            return folder
        }
    }
}
