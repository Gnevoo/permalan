// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.hopline.players.PlayerDataStore
import java.nio.file.Path

/**
 * Hopline's [PlayerDataStore] for a permanent world: every relative path (`identities.json`, `skins.json`,
 * `skins/<sha256>.png`) lives under `worlds/<cloudId>/` in the world's cloud, exactly where PermaLAN kept
 * its identities and skins before they moved to Hopline.
 */
class CloudPlayerDataStore(
    private val backend: StorageBackend,
    private val cloudId: String,
) : PlayerDataStore {

    private val rootPrefix = "worlds/$cloudId/"

    private fun full(path: String): String = rootPrefix + path

    override fun readSmall(path: String): PlayerDataStore.Versioned? {
        val versioned = backend.readSmall(full(path)) ?: return null
        return PlayerDataStore.Versioned(versioned.bytes, versioned.etag)
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): PlayerDataStore.Write =
        when (val result = backend.writeIfMatch(full(path), bytes, expectedEtag)) {
            is CasResult.Ok -> PlayerDataStore.Write.Ok(result.etag)
            is CasResult.Conflict -> PlayerDataStore.Write.Conflict(result.currentEtag)
        }

    override fun upload(path: String, file: Path) {
        backend.upload(full(path), file)
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray =
        backend.readRange(full(path), offset, length)

    override fun list(prefix: String): List<PlayerDataStore.Entry> =
        backend.list(full(prefix)).map { PlayerDataStore.Entry(it.path.removePrefix(rootPrefix), it.size) }
}
