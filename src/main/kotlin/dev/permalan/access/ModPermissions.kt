// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.mods.ModListAuthority
import dev.permalan.mods.ModListSignature
import java.util.concurrent.ConcurrentHashMap

/** The mods permission of the world's creator, for the list of mod files. */
class ModPermissions(private val authority: () -> WorldAuthority) : ModListAuthority {
    private val refreshed = ConcurrentHashMap<String, Long>()

    override fun hasCreator(backend: StorageBackend, cloudId: String): Boolean = fresh(backend, cloudId).hasCreator(cloudId)

    override fun canManageMods(backend: StorageBackend, cloudId: String): Boolean = fresh(backend, cloudId).canManageMods(cloudId)

    override fun sign(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray): ModListSignature? =
        fresh(backend, cloudId).sign(cloudId, purpose, bytes)?.let { ModListSignature(it.key, it.signature) }

    override fun verify(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray, signature: ModListSignature): Boolean =
        fresh(backend, cloudId).verify(cloudId, purpose, bytes, signature.key, signature.signature)

    /** One operation asks several times in a row: the cloud is read once. Without it, the last known permissions hold. */
    private fun fresh(backend: StorageBackend, cloudId: String): WorldAuthority {
        val authority = authority()
        val last = refreshed[cloudId]
        if (last == null || System.nanoTime() - last > FRESH_NANOS) {
            try {
                authority.refresh(backend, cloudId)
                refreshed[cloudId] = System.nanoTime()
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not read the permissions of world {}, using the last known ones: {}", cloudId, e.toString())
            }
        }
        return authority
    }

    private companion object {
        const val FRESH_NANOS = 5_000_000_000L
    }
}
