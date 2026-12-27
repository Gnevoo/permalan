// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.hopline.players.HoplineIdentity
import dev.hopline.players.IdentityRegistry
import dev.permalan.cloud.CloudPlayerDataStore
import dev.permalan.compat.onlineProfiles
import dev.permalan.compat.ownUuid
import net.minecraft.client.Minecraft
import java.util.Locale
import java.util.UUID

/** What the screen and the commands do with the world's permissions. Worker threads, except where it says otherwise. */
object PermissionEditor {
    data class Player(val uuid: UUID, val name: String)

    /** Everyone who has played in the world or has permissions, by name. The creator is not one of them. */
    fun players(world: LocalAccess.World, permissions: WorldPermissions?): List<Player> {
        val found = LinkedHashMap<UUID, Player>()
        permissions?.members?.forEach { found[it.uuid] = Player(it.uuid, it.name) }
        // The game that hosts has them; a guest reads them from the cloud.
        val registry = world.server?.let { HoplineIdentity.activeRegistry() }
            ?: IdentityRegistry(CloudPlayerDataStore(world.backend, world.cloudId), autoSave = false).also { it.load() }
        for (entry in registry.snapshot().players.values) found[entry.uuid] = Player(entry.uuid, entry.name)
        for (profile in onlineProfiles(Minecraft.getInstance())) {
            val name = profile.name ?: continue
            found.getOrPut(profile.id) { Player(profile.id, name) }
        }
        val creator = permissions?.creator?.uuid ?: ownUuid(Minecraft.getInstance())
        return found.values.filter { it.uuid != creator }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    /** Gives each player exactly these permissions and tells whoever hosts. Only works on the creator's PC. */
    fun save(world: LocalAccess.World, changes: Map<Player, Set<Permission>>): WorldPermissions =
        edit(world, changes.mapValues { (_, permissions) -> { _: Set<Permission> -> permissions } })

    /** The same, from the permissions that each player has at the time. */
    fun edit(world: LocalAccess.World, changes: Map<Player, (Set<Permission>) -> Set<Permission>>): WorldPermissions {
        val keys = PlayerKeys.read(world.backend, world.cloudId)
        val saved = WorldAuthority.local.edit(world.backend, world.cloudId) { current ->
            changes.entries.fold(current) { result, (player, change) ->
                val before = result.member(player.uuid)
                // A key proved to this game is worth more than the one left in the cloud.
                val key = HostAccess.provenKey(player.uuid) ?: keys[player.uuid] ?: before?.key
                result.with(Member(player.uuid, player.name, change(before?.permissions.orEmpty()), key))
            }
        }
        LocalAccess.changed(world)
        return saved
    }

    /** Whether this PC can say that it is the creator: the world was made permanent here, with an account of its own. */
    fun mayClaim(): Boolean {
        val cloudId = LocalAccess.cloudId() ?: return false
        return !WorldAuthority.local.isCreator(cloudId) && Ownership.ownsWorld(cloudId)
    }

    /** Records this PC as the creator, also in place of another. Null when it could not. */
    fun claim(world: LocalAccess.World): WorldPermissions? {
        val mc = Minecraft.getInstance()
        val uuid = ownUuid(mc) ?: return null
        val claimed = WorldAuthority.local.claim(world.backend, world.cloudId, uuid, mc.user.name, replace = true)
            ?.takeIf { it.isCreator(WorldAuthority.local.ownKey) } ?: return null
        LocalAccess.changed(world)
        return claimed
    }

    /** Believes whoever the world's cloud says is the creator now, for when they lost their key. */
    fun trustAgain(world: LocalAccess.World): WorldPermissions? {
        WorldAuthority.local.forget(world.cloudId)
        val permissions = WorldAuthority.local.refresh(world.backend, world.cloudId)
        LocalAccess.changed(world)
        return permissions
    }
}
