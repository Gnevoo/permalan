// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.compat.show
import dev.hopline.compat.mcVersionName
import dev.hopline.compat.mcProtocolVersion
import dev.hopline.compat.toastSink
import dev.permalan.PermaLan
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.invite.InviteCodec
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.world.ServerAppearance
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.network.chat.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object ServerListBridge : dev.hopline.invite.InviteScheme {
    private const val SETTINGS_CACHE_MILLIS = 60_000L

    private data class CachedWorldSettings(val settings: WorldSettings, val atMillis: Long)
    private val SETTINGS_CACHE = ConcurrentHashMap<String, CachedWorldSettings>()

    private val PING_EXECUTOR = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "PermaLAN-ServerList-Ping").apply { isDaemon = true }
    }

    override val prefix: String = InviteCodec.PREFIX

    override fun nameOf(text: String): String? = InviteCodec.decode(text)?.name?.ifBlank { "PermaLAN" }

    @JvmStatic
    fun isPermaLan(ip: String?): Boolean = ip?.trim()?.startsWith(InviteCodec.PREFIX) == true

    override fun join(parent: Screen, data: ServerData) {
        val invite = InviteCodec.decode(data.ip)
        if (invite == null) {
            SystemToast.add(
                Minecraft.getInstance().toastSink,
                dev.hopline.compat.TOAST_PERIODIC,
                Component.translatable("permalan.serverlist.invalid_title"),
                Component.translatable("permalan.serverlist.invalid"),
            )
            return
        }
        if (GboxesJoin.needsPicker(invite)) {
            // A gboxes world needs the player's own Google account first (Google Picker); the
            // picker signs in once and then comes back here, where the account now exists.
            Minecraft.getInstance().show(
                GboxesPickerScreen(parent, invite) { _ -> join(parent, data) },
            )
            return
        }
        Minecraft.getInstance().show(JoinPermaLanScreen(parent, invite))
    }

    /** World settings for the server list, cached per cloud id for 60 s. */
    private fun settingsFor(backend: StorageBackend, cloudId: String): WorldSettings {
        val now = System.currentTimeMillis()
        val cached = SETTINGS_CACHE[cloudId]
        if (cached != null) {
            val age = now - cached.atMillis
            if (age in 0 until SETTINGS_CACHE_MILLIS) return cached.settings
        }
        val fresh = WorldSettingsStore.read(backend, cloudId).first
        SETTINGS_CACHE[cloudId] = CachedWorldSettings(fresh, now)
        return fresh
    }

    override fun ping(data: ServerData, onCompleted: Runnable?) {
        val ip = data.ip
        PING_EXECUTOR.execute {
            var longStatus: Component = Component.translatable("permalan.serverlist.motd.error")
                .withStyle(ChatFormatting.RED)
            var shortStatus: Component = Component.literal("PermaLAN")
            var appearance: WorldSettings? = null
            var iconBytes: ByteArray? = null
            try {
                val invite = InviteCodec.decode(ip)
                if (invite != null) {
                    val label = when (invite.provider) {
                        "gdrive" -> "Google Drive"
                        "gscript" -> "Google Drive"
                        "gboxes" -> "Google Drive"
                        "dropbox" -> "Dropbox"
                        "s3" -> "S3"
                        else -> invite.provider
                    }
                    val account = if (invite.provider == BoxWorld.PROVIDER) {
                        // The ping cannot read a gboxes world without the player's own Picker
                        // account: say what to do instead of storing a blank-token invite account.
                        GboxesJoin.accountFor(invite)
                    } else {
                        PermaLanClient.store.addInviteAccount(
                            invite.provider,
                            invite.appKey,
                            invite.refreshToken,
                            label,
                        )
                    }
                    if (account == null) {
                        longStatus = Component.translatable("permalan.gboxes.join.ping_no_account")
                            .withStyle(ChatFormatting.YELLOW)
                    } else {
                        PermaLanClient.store.rememberGuestWorld(invite.cloudId, account.id)
                        val backend = Backends.forWorld(account, invite.cloudId)
                        // The world may have been moved by another client since it was first opened.
                        runCatching { backend.recheckRedirect() }
                        appearance = try {
                            settingsFor(backend, invite.cloudId)
                        } catch (e: Exception) {
                            PermaLan.LOG.warn("Server list ping: could not read world settings: {}", e.javaClass.simpleName)
                            null
                        }
                        val leaseManager = LeaseManager(
                            backend,
                            "worlds/${invite.cloudId}/lease.json",
                            Holder("permalan-serverlist", "PermaLAN"),
                        )
                        when (val status = leaseManager.status()) {
                            is LeaseStatus.Alive -> {
                                val host = status.lease.holder?.name ?: "?"
                                longStatus = Component.translatable("permalan.serverlist.motd.hosting", host)
                                    .withStyle(ChatFormatting.GREEN)
                                shortStatus = Component.translatable("permalan.serverlist.status.hosting", host)
                                    .withStyle(ChatFormatting.GREEN)
                            }
                            is LeaseStatus.Handoff -> {
                                longStatus = Component.translatable("permalan.serverlist.motd.handoff")
                                    .withStyle(ChatFormatting.YELLOW)
                                shortStatus = Component.translatable("permalan.serverlist.status.handoff")
                                    .withStyle(ChatFormatting.YELLOW)
                            }
                            is LeaseStatus.Idle, LeaseStatus.Absent, is LeaseStatus.Expired -> {
                                val gone = dev.permalan.world.StopPermanence.isDeleted(JoinFlow.extractHead(status))
                                longStatus = Component.translatable(if (gone) "permalan.serverlist.motd.deleted" else "permalan.serverlist.motd.idle")
                                    .withStyle(ChatFormatting.GRAY)
                                shortStatus = Component.translatable("permalan.serverlist.status.idle")
                                    .withStyle(ChatFormatting.GRAY)
                            }
                        }
                        val hash = appearance?.iconHash
                        if (hash != null) {
                            iconBytes = ServerAppearance.iconFor(
                                backend,
                                invite.cloudId,
                                hash,
                                Minecraft.getInstance().gameDirectory.toPath(),
                            )
                        }
                    }
                } else {
                    longStatus = Component.translatable("permalan.serverlist.motd.invalid")
                        .withStyle(ChatFormatting.RED)
                }
            } catch (e: Exception) {
                if (DriveProblems.isBrokerDown(e)) {
                    longStatus = Component.translatable("permalan.serverlist.motd.drive_down")
                        .withStyle(ChatFormatting.YELLOW)
                } else {
                    PermaLan.LOG.warn("Server list ping failed: {}", e.javaClass.simpleName)
                    longStatus = Component.translatable("permalan.serverlist.motd.error")
                        .withStyle(ChatFormatting.RED)
                }
                shortStatus = Component.literal("PermaLAN")
                appearance = null
                iconBytes = null
            }
            val finalLongStatus = longStatus
            val finalShortStatus = shortStatus
            val finalAppearance = appearance
            val finalIconBytes = iconBytes
            Minecraft.getInstance().execute {
                val settings = finalAppearance
                if (settings != null && (settings.motdLine1.isNotBlank() || settings.motdLine2.isNotBlank())) {
                    data.motd = Component.empty()
                        .append(ServerAppearance.formatMotd(settings.motdLine1))
                        .append("\n")
                        .append(ServerAppearance.formatMotd(settings.motdLine2))
                    data.status = finalShortStatus
                    data.playerList = listOf(finalLongStatus)
                } else {
                    data.motd = finalLongStatus
                    data.status = Component.literal("PermaLAN")
                    data.playerList = emptyList()
                }
                if (settings != null) {
                    if (settings.iconHash == null) {
                        if (data.iconBytes != null) {
                            // null is how vanilla clears a server icon; 1.21.1's mappings just mark the parameter non-null.
                            @Suppress("TYPE_MISMATCH_BASED_ON_JAVA_ANNOTATIONS")
                            data.setIconBytes(null)
                        }
                    } else {
                        val valid = finalIconBytes?.let { dev.hopline.compat.validServerIcon(it) }
                        if (valid != null && !valid.contentEquals(data.iconBytes)) {
                            data.setIconBytes(valid)
                        }
                    }
                }
                data.version = Component.literal(mcVersionName())
                data.protocol = mcProtocolVersion()
                data.ping = 0L
                dev.hopline.compat.markPinged(data)
                onCompleted?.run()
            }
        }
    }

    /**
     * A permanent world lives in the server list, not in Singleplayer: true when [levelId] is bound to a
     * cloud world whose account still exists (so a server entry can always be built for it).
     */
    @JvmStatic
    fun isPermanentWorld(levelId: String): Boolean = try {
        val store = PermaLanClient.store
        val binding = store.binding(levelId)
        binding?.cloudId != null && store.account(binding.accountId) != null
    } catch (e: Exception) {
        false
    }

    /**
     * Makes sure every permanent world of this PC has an entry in [list] (matched by cloud id, so an
     * entry added earlier from an invite counts). Returns how many entries were added; saves if any.
     */
    @JvmStatic
    fun ensurePermanentEntries(list: ServerList): Int {
        val store = PermaLanClient.store
        val known = try { store.knownRemoteWorlds() } catch (e: Exception) { return 0 }
        if (known.isEmpty()) return 0
        // Worlds the player removed from the list stay removed until they add an invite again.
        val present = HashSet<String>(store.hiddenFromServerList())
        for (i in 0 until list.size()) {
            val ip = list.get(i).ip
            if (isPermaLan(ip)) InviteCodec.decode(ip)?.let { present.add(it.cloudId) }
        }
        var added = 0
        for ((levelId, cloudId) in known) {
            if (cloudId in present) continue
            val name = dev.permalan.client.setup.prettyWorldName(levelId)
            val invite = store.inviteFor(levelId, name) ?: continue
            list.add(dev.hopline.compat.otherServerData(name, InviteCodec.encode(invite)), false)
            present.add(cloudId)
            added++
        }
        if (added > 0) list.save()
        return added
    }

    /**
     * The player wants [data] gone. For a permanent world of their own that can mean two things, so they are asked;
     * [fromList] only takes the entry away. False for every other entry: the game asks its own question.
     */
    @JvmStatic
    fun asksDelete(parent: Screen, data: ServerData, fromList: Runnable): Boolean = try {
        val store = PermaLanClient.store
        val binding = InviteCodec.decode(data.ip)?.let { store.bindingForCloud(it.cloudId) }
        val cloudId = binding?.cloudId
        if (cloudId == null || !store.mayDeleteCloud(binding.levelId)) {
            false
        } else {
            Minecraft.getInstance().show(dev.permalan.client.ui.DeleteChoiceScreen(parent, binding.levelId, cloudId, fromList))
            true
        }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not tell whose world is being removed: {}", e.toString())
        false
    }

    /** A PermaLAN entry the player deleted: remember it, so it is not added back on the next screen open. */
    override fun onEntryRemoved(data: ServerData) {
        if (!isPermaLan(data.ip)) return
        val invite = InviteCodec.decode(data.ip) ?: return
        runCatching { PermaLanClient.store.setHiddenFromServerList(invite.cloudId, true) }
            .onFailure { PermaLan.LOG.warn("Could not remember the removed server entry: {}", it.message) }
    }

    /** Adding an invite again brings back a world the player had removed from the list. */
    override fun onEntryAdded(data: ServerData) {
        InviteCodec.decode(data.ip)?.let { invite ->
            runCatching { PermaLanClient.store.setHiddenFromServerList(invite.cloudId, false) }
        }
    }

    /** Permanent worlds are listed in Multiplayer instead of Singleplayer. */
    override fun onServerListOpened(list: ServerList) {
        openList = java.lang.ref.WeakReference(list)
        ensurePermanentEntries(list)
    }

    /**
     * The Multiplayer screen's own list, kept in memory while that screen lives: an entry removed
     * only from a freshly loaded copy would still show there and be written back on its next save.
     */
    @Volatile
    private var openList: java.lang.ref.WeakReference<ServerList>? = null

    /** Entries have come or gone while the Multiplayer screen was in the background. */
    @Volatile
    private var changedSince = false

    /** Whether the Multiplayer screen, which is back with its own [list], has to show it anew. */
    @JvmStatic
    fun changedWhileAway(list: ServerList): Boolean {
        if (!changedSince) return false
        changedSince = false
        ensurePermanentEntries(list)
        return true
    }

    /** Adds the server entry for a world that has just become permanent (outside the Multiplayer screen). */
    @JvmStatic
    fun ensurePermanentEntries(mc: Minecraft): Int = try {
        ensurePermanentEntries(ServerList(mc).also { it.load() }).also { if (it > 0) changedSince = true }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not add permanent worlds to the server list: {}", e.message)
        0
    }

    /** Removes this PC's server-list entries of [cloudId] (B49). Returns how many were removed; saves if any. */
    @JvmStatic
    fun removePermanentEntries(mc: Minecraft, cloudId: String): Int = try {
        val removed = removeFrom(ServerList(mc).also { it.load() }, cloudId)
        // Also from the Multiplayer screen's in-memory list (B49), on the client thread.
        openList?.get()?.let { open ->
            mc.execute {
                runCatching { removeFrom(open, cloudId) }
                changedSince = true
            }
        }
        runCatching { PermaLanClient.store.setHiddenFromServerList(cloudId, false) }
            .onFailure { PermaLan.LOG.warn("Could not forget the removed server entry: {}", it.message) }
        removed
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not remove a world from the server list: {}", e.message)
        0
    }

    /** Removes [cloudId]'s PermaLAN entries from [list] and saves it if any. */
    private fun removeFrom(list: ServerList, cloudId: String): Int {
        val toRemove = ArrayList<ServerData>()
        for (i in 0 until list.size()) {
            val data = list.get(i)
            if (isPermaLan(data.ip) && InviteCodec.decode(data.ip)?.cloudId == cloudId) toRemove.add(data)
        }
        for (data in toRemove) list.remove(data)
        if (toRemove.isNotEmpty()) list.save()
        return toRemove.size
    }
}
