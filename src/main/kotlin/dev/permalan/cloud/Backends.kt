// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.permalan.cloud.dropbox.DropboxBackend
import dev.permalan.cloud.gdrive.DriveBackend
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gboxes.BoxedDriveBackend
import dev.permalan.cloud.gboxes.DriveFiles
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.cloud.gscript.GoogleScriptBackend
import dev.permalan.cloud.s3.S3Backend
import dev.permalan.cloud.s3.S3Config
import dev.permalan.config.CloudAccount

object Backends {
    /**
     * One backend per account for the whole game session: joining again (or hosting after joining)
     * reuses its open HTTP connections and its caches (server time, access token, file ids), which
     * saves several slow round trips on Google Apps Script.
     */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, StorageBackend>()

    fun create(account: CloudAccount): StorageBackend =
        cache.computeIfAbsent("${account.provider}\u0000${account.appKey}\u0000${account.refreshToken}") {
            when (account.provider) {
                "dropbox" -> DropboxBackend(account.appKey, account.refreshToken)
                "gdrive" -> DriveBackend(account.appKey, DriveTokenSource(account.refreshToken))
                "gboxes" -> {
                    val files = DriveFiles(DriveTokenSource(account.refreshToken))
                    BoxedDriveBackend(files, BoxWorld.loadIndex(files, account.appKey), isCreator = BoxWorld.isCreatorKey(account.appKey))
                }
                "gscript" -> GoogleScriptBackend(account.appKey)
                "s3" -> S3Backend(S3Config.parse(account.appKey, account.refreshToken))
                else -> throw IllegalArgumentException("Unknown cloud provider: ${account.provider}")
            }
        }

    private val worlds = java.util.concurrent.ConcurrentHashMap<String, StripedBackend>()

    /**
     * The storage of world [cloudId] whose main cloud is [account]: packs may also live on the
     * extra clouds listed in its `volumes.json`. One instance per world for the whole game
     * session, so the volume list and the pack locations stay cached.
     */
    fun forWorld(account: CloudAccount, cloudId: String): StripedBackend =
        worlds.computeIfAbsent("${account.provider}\u0000${account.appKey}\u0000${account.refreshToken}\u0000$cloudId") {
            StripedBackend(create(account), cloudId, ::openVolume, onMoved = { moved -> onWorldMoved(cloudId, moved) })
        }

    /**
     * Called when a world turns out to have moved to another main cloud, so the client can point
     * its bindings at the new cloud. Set once by the client at start-up.
     */
    @Volatile
    var onWorldMoved: (cloudId: String, moved: MovedTo) -> Unit = { _, _ -> }

    private fun openVolume(spec: VolumeSpec): StorageBackend =
        create(CloudAccount("volume-${spec.id}", spec.provider, spec.appKey, spec.refreshToken, spec.label, 0L))
}
