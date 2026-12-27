// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.hopline.compat.nameOrNull
import dev.hopline.compat.setCommandsForEveryone
import dev.permalan.compat.pvpAllowed
import dev.permalan.compat.setServerIcon
import dev.permalan.PermaLan
import dev.hopline.compat.PlayerKey
import dev.hopline.compat.isOwner
import dev.hopline.compat.keyOf
import dev.hopline.compat.lookupKey
import dev.hopline.compat.offlineKey
import dev.hopline.compat.playerKey
import dev.hopline.compat.setPvp
import dev.hopline.compat.setWhitelistEnabled
import dev.hopline.compat.whitelistEntry
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.mixin.MinecraftServerAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.world.Difficulty
import net.minecraft.world.level.GameType
import net.minecraft.world.level.storage.LevelResource
import java.lang.ref.WeakReference

object WorldSettingsApplier {
    /** The server whose settings give commands to every player; null when the option is off. */
    @Volatile
    private var commandsForEveryoneOn: WeakReference<IntegratedServer>? = null

    /** Whether the settings applied to [server] have "Commands for everyone" on. Cheap: asked on every permission check. */
    @JvmStatic
    fun commandsForEveryone(server: IntegratedServer): Boolean = commandsForEveryoneOn?.get() === server

    /**
     * The settings a world gets the first time it is hosted: the rules it is played with now, instead of
     * the defaults. Without this, a hard or creative world turned normal and survival on becoming permanent.
     * A world Hopline shared before also keeps the choices made there. Server thread.
     */
    fun rulesOf(server: IntegratedServer): WorldSettings {
        val worldDir = (server as MinecraftServerAccessor).storageSource.getLevelPath(LevelResource.ROOT)
        return HoplineWorldFiles.settings(
            worldDir,
            WorldSettings(
                difficulty = (server.worldData.difficulty as Enum<*>).name,
                defaultGameMode = (server.defaultGameType as Enum<*>).name,
                pvp = pvpAllowed(server),
            ),
        )
    }

    /**
     * Applies [s] to [server] on the server thread.
     * Returns whitelist player names that could not be resolved in online mode.
     */
    fun apply(server: IntegratedServer, s: WorldSettings): List<String> {
        val settings = WorldSettingsStore.normalize(s)

        val difficulty = Difficulty.byName(settings.difficulty) ?: Difficulty.NORMAL
        server.setDifficulty(difficulty, true)
        setPvp(server, settings.pvp)

        val gameType = GameType.byName(settings.defaultGameMode, GameType.SURVIVAL) ?: GameType.SURVIVAL
        server.setDefaultGameType(gameType)

        val playerList = server.playerList
        // Before the call below: on 26.3+ it already asks for everyone's permissions.
        commandsForEveryoneOn = if (settings.commandsForPlayers) WeakReference(server) else null
        setCommandsForEveryone(server, settings.commandsForPlayers)
        // Clients keep the old command tree until told: resend permission level and commands so
        // newly allowed commands show up (and autocomplete) without reconnecting.
        for (player in playerList.players.toList()) {
            playerList.sendPlayerPermissionLevel(player)
        }
        dev.hopline.players.JoinPolicy.applyOnlineMode(server, settings.onlineMode)

        setWhitelistEnabled(server, settings.whitelistEnabled)
        val whiteList = playerList.whiteList
        for (entry in whiteList.entries.toList()) {
            whiteList.remove(entry)
        }

        //? if >=1.19 {
        val hostProfile = server.singleplayerProfile
        //?} else
        /*val hostProfile = dev.permalan.compat.hostProfileOf(server)*/
        if (hostProfile != null) {
            whiteList.add(whitelistEntry(keyOf(hostProfile)))
            val hostName = hostProfile.nameOrNull
            if (!settings.onlineMode && hostName != null) {
                whiteList.add(whitelistEntry(offlineKey(hostName)))
            }
            hostName?.let { recordedKey(it) }?.let { whiteList.add(whitelistEntry(it)) }
        }

        val unresolved = ArrayList<String>()
        for (name in settings.whitelist) {
            val key: PlayerKey? = if (!settings.onlineMode) {
                offlineKey(name)
            } else {
                val online = playerList.getPlayerByName(name)?.playerKey()
                when {
                    online != null -> online
                    hostProfile != null && name.equals(hostProfile.name, ignoreCase = true) -> keyOf(hostProfile)
                    else -> lookupKey(server, name)
                }
            }
            val recorded = recordedKey(name)
            if (key != null) whiteList.add(whitelistEntry(key))
            if (recorded != null) whiteList.add(whitelistEntry(recorded))
            if (key == null && recorded == null) {
                unresolved.add(name)
            }
        }

        if (unresolved.isNotEmpty()) {
            PermaLan.LOG.warn("Could not resolve whitelist profiles: {}", unresolved.joinToString(", "))
        }

        if (settings.whitelistEnabled) {
            // Resolved on the host: a kicked client may not have PermaLAN (and its lang file).
            val kickMsg = Component.literal(Component.translatable("permalan.settings.whitelist.kicked").string)
            for (player in playerList.players.toList()) {
                if (isOwner(server, player)) continue
                if (!whiteList.isWhiteListed(player.playerKey())) {
                    player.connection.disconnect(kickMsg)
                }
            }
        }

        applyAppearance(server, settings)
        HostController.onSettingsApplied(server, settings)

        return unresolved
    }

    /** The UUID [name] logs in with in this world, which may be neither their Mojang nor their offline one. */
    private fun recordedKey(name: String): PlayerKey? {
        val players = dev.hopline.players.HoplineIdentity.activeRegistry()?.snapshot()?.players ?: return null
        val entry = players.values.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        return keyOf(com.mojang.authlib.GameProfile(entry.uuid, entry.name))
    }

    /** Custom MOTD and server-list icon; any failure is logged and never stops settings from applying. */
    private fun applyAppearance(server: IntegratedServer, settings: WorldSettings) {
        try {
            if (settings.motdLine1.isNotBlank() || settings.motdLine2.isNotBlank()) {
                server.setMotd(legacyMotd(settings.motdLine1) + "\n" + legacyMotd(settings.motdLine2))
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to apply the world MOTD: {}", e.message)
        }
        val hash = settings.iconHash ?: return
        val resolved = try {
            resolveCloud(server)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to apply the world icon: {}", e.message)
            return
        }
        if (resolved == null) {
            PermaLan.LOG.warn("Could not resolve the cloud storage for the world icon")
            return
        }
        val (backend, cloudId) = resolved
        val gameDir = Minecraft.getInstance().gameDirectory.toPath()
        latestIconHash = hash
        // The icon may have to be downloaded (a new host after a handoff has no cached copy), so it
        // is fetched off the server thread and set back on it. A newer settings change wins.
        Thread({
            try {
                val bytes = ServerAppearance.iconFor(backend, cloudId, hash, gameDir)
                if (bytes == null) {
                    PermaLan.LOG.warn("World icon {} is not available; keeping the current server icon", hash)
                    return@Thread
                }
                server.execute {
                    if (latestIconHash == hash) {
                        setServerIcon(server, bytes)
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to apply the world icon: {}", e.message)
            }
        }, "PermaLAN-world-icon").apply { isDaemon = true }.start()
    }

    /** The icon most recently asked for; an older download that finishes late is dropped. */
    @Volatile
    private var latestIconHash: String? = null

    /** Turns only valid '&x' formatting codes into '§x'; any other '&' stays as text. */
    private fun legacyMotd(line: String): String = LEGACY_CODE.replace(line) { "§" + it.groupValues[1] }

    private val LEGACY_CODE = Regex("&([0-9a-fk-orA-FK-OR])")

    private fun resolveCloud(server: IntegratedServer): Pair<StorageBackend, String>? {
        val ctx = try {
            HostController.settingsContext()
        } catch (_: Exception) {
            null
        }
        if (ctx != null && ctx.server === server && ctx.backend != null && ctx.cloudId != null) {
            return ctx.backend to ctx.cloudId
        }
        val levelId = (server as? MinecraftServerAccessor)?.storageSource?.levelId ?: return null
        val store = PermaLanClient.store
        val binding = store.binding(levelId) ?: return null
        val cloudId = binding.cloudId ?: return null
        val account = store.account(binding.accountId) ?: return null
        return Backends.forWorld(account, cloudId) to cloudId
    }
}
