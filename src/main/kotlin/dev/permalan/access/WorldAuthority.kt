// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.PermaLan
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import java.io.IOException
import java.nio.file.Path
import java.util.UUID

/**
 * The permissions of this PC's permanent worlds and this PC's key: reads and writes the signed file, decides which
 * copy holds, and signs or checks signatures for other parts of the mod. [dir] is `config/permalan`.
 */
class WorldAuthority(dir: Path) {
    /** What [sign] returns, both as text to store as it is. */
    data class Signed(val key: String, val signature: String)

    private val trusted = TrustedCreators(dir.resolve("trusted-creators.json"))
    private val key by lazy { SigningKey.loadOrCreate(dir.resolve("signing-key")) }

    /** The public key of this PC. */
    val ownKey: String get() = key.public

    /** The last good permissions of the world, without asking the cloud; null while its creator is not known. */
    fun current(cloudId: String): WorldPermissions? = trusted.current(cloudId)

    /** Whether this PC is the world's creator. */
    fun isCreator(cloudId: String): Boolean = current(cloudId)?.isCreator(ownKey) == true

    /** Whether this PC knows who the creator is, without asking the cloud. Until somebody is, permissions limit nobody. */
    fun hasCreator(cloudId: String): Boolean = trusted.key(cloudId) != null

    /** The creator's key for this world's invites, or null. */
    fun creatorKey(cloudId: String): String? = trusted.key(cloudId)

    fun learnCreatorKey(cloudId: String, creatorKey: String) = trusted.learnKey(cloudId, creatorKey)

    /** Reads the world's permissions from the cloud. The creator puts its last file back when somebody removed or changed it. */
    fun refresh(backend: StorageBackend, cloudId: String): WorldPermissions? {
        val stored = backend.readSmall(PermissionsFile.path(cloudId))
        val current = trusted.accept(cloudId, stored?.bytes) ?: return null
        val intact = stored?.bytes?.let { PermissionsFile.decode(it, cloudId) } == current
        if (!intact && current.isCreator(ownKey)) {
            backend.writeIfMatch(PermissionsFile.path(cloudId), PermissionsFile.encode(current, key), stored?.etag)
            PermaLan.LOG.info("Put back the permissions of world {}", cloudId)
        }
        return current
    }

    /**
     * Records this PC as the world's creator. Without [replace] only when nobody is yet; with it, the file of a
     * creator whose key was lost is replaced, and the other players have to [forget] the old one to believe it.
     */
    fun claim(backend: StorageBackend, cloudId: String, uuid: UUID, name: String, replace: Boolean = false): WorldPermissions? {
        val stored = backend.readSmall(PermissionsFile.path(cloudId))
        val previous = trusted.accept(cloudId, stored?.bytes)
        if (previous?.isCreator(ownKey) == true) return previous
        if (!replace && (stored != null || trusted.key(cloudId) != null)) return previous
        val claimed = WorldPermissions(
            cloudId,
            (previous?.revision ?: 0L) + 1,
            Creator(uuid, name, ownKey),
            previous?.members.orEmpty().filterNot { it.uuid == uuid },
        )
        val bytes = PermissionsFile.encode(claimed, key)
        if (backend.writeIfMatch(PermissionsFile.path(cloudId), bytes, stored?.etag) !is CasResult.Ok) {
            return refresh(backend, cloudId)
        }
        trusted.forget(cloudId)
        return trusted.accept(cloudId, bytes)
    }

    /**
     * What every PC does when it enters the world: learns its permissions, records itself as the creator when nobody
     * is yet and the world is its own ([owns]), and leaves its key for the creator, who puts the ones left meanwhile
     * next to the players that had none.
     */
    fun enter(backend: StorageBackend, cloudId: String, uuid: UUID, name: String, owns: Boolean): WorldPermissions? {
        val known = refresh(backend, cloudId) ?: if (owns) claim(backend, cloudId, uuid, name) else null
        if (known?.isCreator(ownKey) != true) {
            PlayerKeys.publish(backend, cloudId, uuid, ownKey)
            return known
        }
        if (known.members.none { it.key == null }) return known
        val keys = PlayerKeys.read(backend, cloudId)
        return edit(backend, cloudId) { now ->
            now.copy(members = now.members.map { if (it.key == null) it.copy(key = keys[it.uuid]) else it })
        }
    }

    /** Changes the permissions. Only the creator can; [change] may run again when another of its PCs wrote meanwhile. */
    fun edit(backend: StorageBackend, cloudId: String, change: (WorldPermissions) -> WorldPermissions): WorldPermissions {
        repeat(EDIT_ATTEMPTS) {
            val stored = backend.readSmall(PermissionsFile.path(cloudId))
            val current = trusted.accept(cloudId, stored?.bytes)
            check(current != null && current.isCreator(ownKey)) { "only the world's creator can change its permissions" }
            val changed = change(current)
            if (changed == current) return current
            check(changed.members.size <= WorldPermissions.MAX_MEMBERS) { "too many players with permissions" }
            val bytes = PermissionsFile.encode(changed.copy(revision = current.revision + 1), key)
            if (backend.writeIfMatch(PermissionsFile.path(cloudId), bytes, stored?.etag) is CasResult.Ok) {
                return trusted.accept(cloudId, bytes)!!
            }
        }
        throw IOException("the world's permissions keep changing")
    }

    /** Forgets who the creator is, to believe the file in the cloud again. For a creator who lost its key. */
    fun forget(cloudId: String) = trusted.forget(cloudId)

    /** Whether this PC may change the mods of the world. False while the world's creator is not known. */
    fun canManageMods(cloudId: String): Boolean = current(cloudId)?.keyMay(Permission.MODS, ownKey) == true

    /** Signs [bytes] as somebody who may manage the world's mods; null for anybody else. [purpose] is a fixed text per use. */
    fun sign(cloudId: String, purpose: String, bytes: ByteArray): Signed? =
        if (canManageMods(cloudId)) Signed(ownKey, key.sign(cloudId, purpose, bytes)) else null

    /** Whether [signature] is good and [key] may manage the world's mods right now. */
    fun verify(cloudId: String, purpose: String, bytes: ByteArray, key: String, signature: String): Boolean =
        current(cloudId)?.keyMay(Permission.MODS, key) == true && SigningKey.verify(cloudId, purpose, bytes, key, signature)

    /** Answers a host's [challenge], which proves this PC has its key. */
    internal fun prove(cloudId: String, challenge: String): String = key.sign(cloudId, JOIN_PURPOSE, challenge.toByteArray(Charsets.UTF_8))

    companion object {
        private const val EDIT_ATTEMPTS = 4
        private const val JOIN_PURPOSE = "permalan-join-v1"

        /** The one of this game. */
        @JvmStatic
        val local: WorldAuthority get() = PermaLanClient.store.authority

        internal fun proves(cloudId: String, challenge: String, key: String, proof: String): Boolean =
            SigningKey.verify(cloudId, JOIN_PURPOSE, challenge.toByteArray(Charsets.UTF_8), key, proof)
    }
}
