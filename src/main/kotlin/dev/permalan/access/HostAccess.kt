// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.hopline.compat.isOwner
import dev.hopline.compat.playerListOrNull
import dev.hopline.skins.SkinService
import dev.hopline.players.SkinAccess
import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.compat.isOnThisComputer
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsApplier
import dev.permalan.world.WorldSettingsStore
import dev.permalan.world.toSkinSettings
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Host side: applies the world's permissions to everyone who plays, the host included. While the world's creator is
 * not known (a world of an older version that its creator has not opened yet) nothing changes: the host does it all.
 */
object HostAccess {
    private const val COMMANDS_LEVEL = 4
    private const val EVERYONE_LEVEL = 2
    private const val NO_LEVEL = 0
    private const val RELOAD_PAUSE_MILLIS = 2_000L

    private class World(
        val server: IntegratedServer,
        val cloudId: String,
        val permissions: WorldPermissions?,
        val settings: WorldSettings,
    ) {
        fun with(permissions: WorldPermissions? = this.permissions, settings: WorldSettings = this.settings) =
            World(server, cloudId, permissions, settings)
    }

    /** A guest's connection and what it has proved. [connection] tells it from an earlier player with the same UUID. */
    private class Guest(val connection: Any, val challenge: String, val authenticated: Boolean) {
        @Volatile var provenKey: String? = null
    }

    @Volatile
    private var world: World? = null
    private val guests = ConcurrentHashMap<UUID, Guest>()
    private val random = SecureRandom()

    @Volatile
    private var lastReload = 0L

    /** The world [server] runs is the permanent world [cloudId]. Before anybody enters it uses the last known permissions. */
    fun begin(server: IntegratedServer, cloudId: String) {
        if (world?.server === server) return
        guests.clear()
        val settings = WorldSettingsStore.readCache(Minecraft.getInstance().gameDirectory.toPath(), cloudId)
        world = World(server, cloudId, WorldAuthority.local.current(cloudId), settings)
    }

    fun end(server: IntegratedServer) {
        if (world?.server !== server) return
        world = null
        guests.clear()
    }

    /** The settings that say what everybody may do. The caller resends the commands to the players. */
    fun useSettings(server: IntegratedServer, settings: WorldSettings) {
        world = world?.takeIf { it.server === server }?.with(settings = settings) ?: return
    }

    /** New permissions: every player is told and gets its commands again. Server thread. */
    fun usePermissions(server: IntegratedServer, permissions: WorldPermissions?) {
        val current = world?.takeIf { it.server === server } ?: return
        if (permissions == current.permissions) return
        world = current.with(permissions = permissions)
        for (player in server.playerListOrNull?.players.orEmpty().toList()) tell(server, player)
    }

    /**
     * The command level of a player: 0 for none, 4 for an operator, null to leave it to the game. [owner] is whether
     * the game takes the player for the one on this computer, for when it has not entered yet.
     */
    @JvmStatic
    fun commandLevel(server: MinecraftServer, player: UUID, owner: Boolean): Int? {
        val world = world?.takeIf { it.server === server } ?: return null
        val permissions = world.permissions ?: return when {
            //? if >=26.3 {
            /*// It ignores the guests' command access unless the world itself allows commands, so in a world created
            // without cheats "Commands for everyone" gave commands to nobody, not even the host.
            world.settings.commandsForPlayers && !server.worldData.isAllowCommands -> if (owner) COMMANDS_LEVEL else EVERYONE_LEVEL
            *///?}
            else -> null
        }
        return when {
            permissions.allows(Permission.COMMANDS, world, player, owner) -> COMMANDS_LEVEL
            world.settings.commandsForPlayers -> EVERYONE_LEVEL
            else -> NO_LEVEL
        }
    }

    /** Whether [player] may use `/skin`, for Hopline; null to leave it to Hopline's own rule. */
    fun skinAccess(player: ServerPlayer): SkinAccess? {
        val world = world ?: return null
        val permissions = world.permissions ?: return null
        val owner = isOwner(world.server, player)
        return when {
            permissions.allows(Permission.COMMANDS, world, player.uuid, owner) -> SkinAccess.ALL
            world.settings.customSkinCommands -> SkinAccess.OWN
            permissions.allows(Permission.SKIN, world, player.uuid, owner) -> SkinAccess.OWN
            else -> SkinAccess.NONE
        }
    }

    fun may(player: ServerPlayer, permission: Permission): Boolean {
        val world = world ?: return false
        val owner = isOwner(world.server, player)
        return world.permissions?.allows(permission, world, player.uuid, owner) ?: owner
    }

    /** Whether whoever plays on this computer may; true in worlds without permissions, where the host does everything. */
    fun hostMay(permission: Permission): Boolean {
        val permissions = world?.permissions ?: return true
        return permissions.may(permission, dev.permalan.compat.ownUuid(Minecraft.getInstance()), WorldAuthority.local.ownKey)
    }

    fun permissions(): WorldPermissions? = world?.permissions

    /** The key that the player with this UUID has proved to have, if it is playing. */
    fun provenKey(player: UUID): String? = guests[player]?.provenKey

    /** A player entered: it gets its permissions and a challenge to prove who it is. Server thread. */
    fun onPlayerJoined(server: IntegratedServer, player: ServerPlayer) {
        if (world?.server !== server || player.isOnThisComputer) return
        val challenge = ByteArray(24).also(random::nextBytes).let(Base64.getEncoder()::encodeToString)
        guests[player.uuid] = Guest(player.connection, challenge, server.usesAuthentication())
        tell(server, player)
    }

    /** [proof] answers the challenge of [player] with [key]. Server thread. */
    fun onProof(player: ServerPlayer, key: String, proof: String) {
        val world = world ?: return
        val guest = guestOf(player) ?: return
        if (guest.provenKey != null) return
        if (!WorldAuthority.proves(world.cloudId, guest.challenge, key, proof)) {
            PermaLan.LOG.warn("{} answered with a wrong signature; its permissions do not change", player.gameProfile.name)
            return
        }
        guest.provenKey = key
        if (world.permissions != null) tell(world.server, player)
    }

    /**
     * Somebody changed the world's settings or permissions in the cloud: reads them again and applies them. Anybody
     * may ask while the creator is not known, because its creator, as a guest, has to be able to say so.
     */
    fun onReloadRequest(player: ServerPlayer, backend: StorageBackend) {
        val world = world ?: return
        if (world.permissions != null && !may(player, Permission.MENU)) return
        val now = System.currentTimeMillis()
        if (now - lastReload < RELOAD_PAUSE_MILLIS) return
        lastReload = now
        val server = world.server
        Thread({
            try {
                // What several people change one after the other is read once.
                Thread.sleep(RELOAD_PAUSE_MILLIS)
                val settings = WorldSettingsStore.read(backend, world.cloudId).first
                WorldSettingsStore.writeCache(Minecraft.getInstance().gameDirectory.toPath(), world.cloudId, settings)
                val permissions = WorldAuthority.local.refresh(backend, world.cloudId)
                server.execute {
                    usePermissions(server, permissions)
                    WorldSettingsApplier.apply(server, settings)
                    SkinService.applySettings(server, settings.toSkinSettings())
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not read the world's settings and permissions again: {}", e.toString())
            }
        }, "PermaLAN-Access-Reload").apply { isDaemon = true }.start()
    }

    private fun WorldPermissions.allows(permission: Permission, world: World, player: UUID, owner: Boolean): Boolean {
        val playing = world.server.playerListOrNull?.getPlayer(player)
        // Whoever is on this computer counts by its key too: hosting gives nothing by itself.
        if (playing?.isOnThisComputer ?: owner) return may(permission, player, WorldAuthority.local.ownKey)
        val guest = playing?.let(::guestOf)
        return may(permission, player, guest?.provenKey, guest?.authenticated == true)
    }

    private fun guestOf(player: ServerPlayer): Guest? = guests[player.uuid]?.takeIf { it.connection === player.connection }

    private fun tell(server: IntegratedServer, player: ServerPlayer) {
        val world = world ?: return
        val guest = guestOf(player)
        if (guest != null) {
            val flags = LinkedHashSet<String>()
            world.permissions?.let { permissions ->
                flags.add(AccessPayload.CREATOR_KNOWN)
                if (permissions.isCreator(player.uuid, guest.provenKey, guest.authenticated)) flags.add(AccessPayload.CREATOR)
                Permission.values().filter { permissions.allows(it, world, player.uuid, false) }.mapTo(flags) { it.id }
            }
            val payload = AccessPayload(world.cloudId, guest.challenge, flags)
            try {
                dev.hopline.compat.sendCustomPayload(player, AccessPayload.ID, payload, payload::write)
            } catch (e: Exception) {
                // NeoForge refuses to send what the other side has not registered: a guest without this version
                PermaLan.LOG.debug("{} cannot be told its permissions: {}", player.gameProfile.name, e.toString())
            }
        }
        server.playerList.sendPlayerPermissionLevel(player)
    }
}
