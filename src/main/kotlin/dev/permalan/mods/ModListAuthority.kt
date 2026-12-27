// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.permalan.cloud.StorageBackend

/** A signature and the public key it was made with, both as text that only the [ModListAuthority] understands. */
data class ModListSignature(val key: String, val signature: String)

/**
 * Who may decide a world's mods. Everybody who can join has the key to its cloud and can write any file there, so
 * what counts is a signature, not where a file was found. The calls may read the cloud: never on the render thread.
 */
interface ModListAuthority {
    /** Whether the world has a known creator. Until then nobody can sign, and mods work as they always did. */
    fun hasCreator(backend: StorageBackend, cloudId: String): Boolean

    fun canManageMods(backend: StorageBackend, cloudId: String): Boolean

    /** Signs [bytes] with this player's key, or null when they may not manage the world's mods. */
    fun sign(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray): ModListSignature?

    /** Whether somebody who may manage the world's mods now signed exactly [bytes] for this world and [purpose]. */
    fun verify(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray, signature: ModListSignature): Boolean

    /** Trusts nobody: no list is published and none is offered. */
    object Nobody : ModListAuthority {
        override fun hasCreator(backend: StorageBackend, cloudId: String) = false
        override fun canManageMods(backend: StorageBackend, cloudId: String) = false
        override fun sign(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray): ModListSignature? = null
        override fun verify(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray, signature: ModListSignature) = false
    }

    companion object {
        @Volatile
        var current: ModListAuthority = Nobody

        /** Whether this player may change which mods the world has. Without a known creator everybody may, as always. */
        fun mayChangeMods(backend: StorageBackend, cloudId: String): Boolean =
            current.let { !it.hasCreator(backend, cloudId) || it.canManageMods(backend, cloudId) }
    }
}
