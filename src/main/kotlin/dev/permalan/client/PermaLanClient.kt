package dev.permalan.client

import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.compat.publishLan
import dev.hopline.compat.chatMessage
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.hopline.compat.leaveWorld
import dev.permalan.PermaLan
import dev.permalan.client.setup.SetupIntroScreen
import dev.permalan.client.ui.CloudIndicator
import dev.permalan.config.PermaLanStore
import dev.permalan.mixin.MinecraftServerAccessor
import dev.permalan.world.WorldSettingsStore
import net.minecraft.core.UUIDUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import dev.hopline.compat.MessageScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.storage.LevelResource
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

object PermaLanClient {
    /** True when this game runs the world (singleplayer or PermaLAN host), i.e. not a guest. */
    @JvmStatic
    fun isLocalHost(): Boolean = Minecraft.getInstance().singleplayerServer != null

    private const val AUTO_PUBLISH_TIMEOUT_MS = 120_000L

    /** Someone the host does not let in must get to read why. */
    private const val MAX_REJOINS = 4

    // world folder names for which the player declined the prompt during this game session
    private val declined = mutableSetOf<String>()
    private val lanPorts = ConcurrentHashMap<String, Int>()

    @Volatile
    private var pendingAutoPublishLevelId: String? = null

    @Volatile
    private var pendingAutoPublishExpiresAt: Long = 0L

    @Volatile
    private var allowingStop: Boolean = false

    // True while the exit-sync screen of a world being left is up, so its failure is reset once it closes.
    private var wasExitSyncing: Boolean = false

    val store by lazy {
        PermaLanStore(Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("permalan")).also { s ->
            // A world found to have moved to another main cloud: point this PC's bindings at it,
            // so the next host start or join goes straight there.
            dev.permalan.cloud.Backends.onWorldMoved = { cloudId, moved ->
                try {
                    // Whoever plays somebody else's world does not become its owner because it has moved.
                    val own = s.accountForCloud(cloudId)?.let { s.account(it) }?.isOwn == true
                    val acc = if (own) s.addAccount(moved.provider, moved.appKey, moved.refreshToken, moved.label)
                    else s.addInviteAccount(moved.provider, moved.appKey, moved.refreshToken, moved.label)
                    s.rememberGuestWorld(cloudId, acc.id)
                    s.bindingForCloud(cloudId)?.let { s.bindRemote(it.levelId, acc.id, cloudId) }
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not update the bindings of moved world {}: {}", cloudId, e.message)
                }
            }
        }
    }

    private fun currentLevelId(): String? =
        Minecraft.getInstance().singleplayerServer?.let { (it as MinecraftServerAccessor).storageSource.levelId }

    /** Called from the mixin on the SERVER thread after a successful publishServer. */
    @JvmStatic
    fun onLanOpened(server: IntegratedServer, port: Int) {
        val forHoplineInvite = dev.hopline.HoplineHooks.openingLanForInvite
        val id = (server as MinecraftServerAccessor).storageSource.levelId
        lanPorts[id] = port
        PermaLan.LOG.info("LAN world '{}' opened on port {}", id, port)
        // PermaLAN takes this world over (already permanent, or about to ask): hide vanilla's
        // "Local game hosted on port N" line that the Open to LAN screen adds right after (B50).
        if (!forHoplineInvite && (store.binding(id) != null || id !in declined)) {
            dropPublishLineUntil = System.currentTimeMillis() + DROP_PUBLISH_LINE_MS
        }
        val mc = Minecraft.getInstance()
        mc.execute {
            if (store.binding(id) != null) {
                HostController.startFor(server, id)
                return@execute
            }
            if (forHoplineInvite) return@execute
            if (id in declined) return@execute
            mc.show(HoplineConfirmScreen(
                { accepted: Boolean ->
                    if (accepted) {
                        if (store.binding(id) != null) {
                            mc.show(null)
                            mc.chatMessage(Component.translatable("permalan.enable.already"))
                        } else {
                            mc.show(SetupIntroScreen(null, id, store))
                        }
                    } else {
                        mc.show(null)
                        declined.add(id)
                        // Plain LAN world after all: give back the port line we hid.
                        mc.chatMessage(Component.translatable("commands.publish.started", port))
                        mc.chatMessage(Component.translatable("permalan.prompt.declined"))
                    }
                },
                Component.translatable("permalan.prompt.title"),
                Component.translatable("permalan.prompt.message"),
                Component.translatable("permalan.prompt.yes"),
                Component.translatable("permalan.prompt.no")
            ))
        }
    }

    @Volatile
    private var dropPublishLineUntil = 0L
    private const val DROP_PUBLISH_LINE_MS = 5_000L

    /** True once for vanilla's publish line right after PermaLAN took the world over (ChatPublishLineMixin). */
    @JvmStatic
    fun shouldDropPublishLine(message: Component): Boolean {
        if (System.currentTimeMillis() > dropPublishLineUntil) return false
        val contents = message.contents as? net.minecraft.network.chat.contents.TranslatableContents ?: return false
        if (contents.key != "commands.publish.started") return false
        dropPublishLineUntil = 0L
        return true
    }

    @JvmStatic
    fun lanPort(levelId: String): Int? = lanPorts[levelId]

    /** Records the LAN port of a world that is already published but whose publish we did not see. */
    @JvmStatic
    fun recordLanPortIfMissing(levelId: String, port: Int) {
        if (port > 0 && lanPorts.putIfAbsent(levelId, port) == null) {
            PermaLan.LOG.info("LAN port {} recovered for already-published world '{}'", port, levelId)
        }
    }

    @Volatile
    private var allowOpenLevelId: String? = null

    /** Lets the next openWorld(levelId) through without the PermaLAN join check. */
    @JvmStatic
    fun allowOpenOnce(levelId: String) {
        allowOpenLevelId = levelId
    }

    /**
     * Called from WorldOpenFlowsMixin. A world bound to a PermaLAN cloud opened from the singleplayer list goes
     * through the same flow as an invite (connect to the live master, or claim → update → open → LAN).
     * Returns true when the open was taken over.
     */
    @JvmStatic
    fun interceptOpenWorld(levelId: String): Boolean {
        if (allowOpenLevelId == levelId) {
            allowOpenLevelId = null
            return false
        }
        if (pendingAutoPublishLevelId == levelId) return false
        val invite = try {
            store.inviteFor(levelId, levelId)
        } catch (e: Exception) {
            PermaLan.LOG.warn("PermaLAN open check skipped for '{}': {}", levelId, e.message)
            null
        } ?: return false
        val mc = Minecraft.getInstance()
        mc.show(JoinPermaLanScreen(mc.currentScreen, invite, levelId))
        return true
    }

    @JvmStatic
    fun requestAutoPublish(levelId: String) {
        pendingAutoPublishLevelId = levelId
        pendingAutoPublishExpiresAt = System.currentTimeMillis() + AUTO_PUBLISH_TIMEOUT_MS
    }

    private var backupMaintenanceStarted = false
    private var handoffTickCounter = 0

    @JvmStatic
    fun onClientTick() {
        val mc = Minecraft.getInstance()
        if (!backupMaintenanceStarted) {
            backupMaintenanceStarted = true
            Backups.startupMaintenance(mc)
            dev.permalan.handoff.Reach.ahead()
            Thread({ dev.permalan.handoff.HandoffSuccessor.deleteLeftovers(mc) }, "PermaLAN-HandoffCleanup").apply { isDaemon = true }.start()
        }
        dev.permalan.handoff.PeerReporter.tick(mc)
        dev.permalan.handoff.HandoffTitle.tick(mc)
        dev.permalan.handoff.QuietExit.tick(mc)
        dev.permalan.handoff.HandoffSuccessor.tick(mc)
        dev.permalan.compat.KeptJei.tick(mc)
        dev.permalan.handoff.Between.tick(mc)
        dev.permalan.handoff.Seamless.tick(mc)
        dev.permalan.handoff.HostLoss.tick(mc)
        val moving = dev.permalan.handoff.FastRejoin.tick(mc)
        dev.permalan.handoff.Curtain.tick(mc)
        if (moving) return
        if (++handoffTickCounter >= 20) {
            handoffTickCounter = 0
            val srv = mc.singleplayerServer
            if (srv != null && srv.isRunning && HostController.isSessionActive()) {
                srv.execute {
                    dev.permalan.handoff.SuccessorService.serverTick(srv)
                    dev.permalan.handoff.HandoffHost.serverTick(srv)
                }
            }
        }
        if (ExitSync.running) {
            wasExitSyncing = true
            if (ExitSync.checkTimeout()) {
                if (ExitSync.quitAfterSync) {
                    ExitSync.quitAfterSync = false
                    ExitSync.consumeFinished()
                    allowStopNow()
                    mc.stop()
                    return
                }
            } else if (mc.currentScreen !is CloudSaveScreen) {
                val current = mc.currentScreen
                val quitAfterSync = ExitSync.quitAfterSync
                val next = when {
                    quitAfterSync -> null
                    current is MessageScreen -> TitleScreen()
                    current != null -> current
                    mc.level == null -> TitleScreen()
                    else -> null
                }
                if (quitAfterSync || current != null || mc.level == null) {
                    mc.show(CloudSaveScreen(next))
                }
            }
        } else {
            if (wasExitSyncing) {
                // The exit-sync screen closed: the world it belonged to is gone.
                wasExitSyncing = false
                resetWorldSession()
            }
            if (ExitSync.quitAfterSync) {
                ExitSync.quitAfterSync = false
                ExitSync.consumeFinished()
                allowStopNow()
                mc.stop()
                return
            }
        }

        val active = ActiveJoin.current()
        if (active != null && active.role == ActiveJoin.ROLE_GUEST) {
            if (mc.level != null && !mc.isLocalServer) {
                ActiveJoin.markInWorld()
            } else if (mc.level == null) {
                val screen = mc.currentScreen
                if (dev.permalan.handoff.HandoffSuccessor.undecided) {
                    return
                } else if (screen is DisconnectedScreen && active.inWorld) {
                    ActiveJoin.markPrompting()
                    JoinFlow.closeActiveP2p()
                    val hostClosed = dev.hopline.client.HoplineClient.lastDisconnectReasonKey ==
                        "multiplayer.disconnect.server_shutdown"
                    mc.show(HandoffScreen(active, hostClosedServer = hostClosed))
                    return
                } else if (screen is DisconnectedScreen && active.rejoins in 1..MAX_REJOINS) {
                    // Went back to a host that was about to close: go on waiting for the next one.
                    PermaLan.LOG.info("Handoff: could not get back in, waiting for the next host")
                    ActiveJoin.markPrompting()
                    JoinFlow.closeActiveP2p()
                    mc.show(HandoffScreen(active, resume = true))
                    return
                } else if (screen is TitleScreen || screen is JoinMultiplayerScreen) {
                    ActiveJoin.clear()
                }
            }
        }

        if (mc.level == null && mc.singleplayerServer == null && !ExitSync.running) {
            val screen = mc.currentScreen
            if (screen is TitleScreen || screen is JoinMultiplayerScreen) {
                // Back at the menus: no world session owns the cloud icon or the last exit error.
                resetWorldSession()
            }
        }

        val levelId = pendingAutoPublishLevelId ?: return
        // A large modpack can need minutes to open its world: the time only counts back at the menus.
        val opening = when (val running = mc.singleplayerServer) {
            null -> mc.currentScreen.let { it !is TitleScreen && it !is JoinMultiplayerScreen && it !is SelectWorldScreen }
            else -> (running as MinecraftServerAccessor).storageSource.levelId == levelId
        }
        if (opening) {
            pendingAutoPublishExpiresAt = System.currentTimeMillis() + AUTO_PUBLISH_TIMEOUT_MS
        } else if (System.currentTimeMillis() > pendingAutoPublishExpiresAt) {
            pendingAutoPublishLevelId = null
            return
        }
        val server = mc.singleplayerServer ?: return
        if (!server.isRunning) return
        val runningId = (server as MinecraftServerAccessor).storageSource.levelId
        if (runningId != levelId) return
        if (mc.player == null) return
        val port = dev.permalan.handoff.HandoffSuccessor.publishPort(server, levelId)
        if (port == 0) return
        pendingAutoPublishLevelId = null
        if (!server.isPublished) {
            try {
                publishLan(server, server.defaultGameType, false, port ?: dev.permalan.util.GamePort.free())
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to auto-publish world '{}': {}", levelId, e.message)
            }
        }
    }

    @JvmStatic
    fun invite() {
        val line = HostController.inviteLine()
        if (line == null) {
            HostController.showChat(Component.translatable("permalan.net.none"))
        } else {
            HostController.showChat(line)
        }
    }

    @JvmStatic
    fun address() {
        val lines = HostController.addressLines()
        if (lines.isEmpty()) {
            HostController.showChat(Component.translatable("permalan.net.none"))
        } else {
            for (line in lines) {
                HostController.showChat(line)
            }
        }
    }

    @Volatile
    private var lastEnableMillis = 0L
    private const val ENABLE_DEBOUNCE_MILLIS = 3_000L

    @JvmStatic
    fun enable(): Component {
        val id = currentLevelId() ?: return Component.translatable("permalan.enable.no_world")
        if (store.binding(id) != null) {
            return Component.translatable("permalan.enable.already")
        }
        val mc = Minecraft.getInstance()
        // Lock: only once the world has fully loaded, and never twice at the same time.
        val server = mc.singleplayerServer
        if (server == null || !server.isRunning || mc.player == null || mc.level == null) {
            return Component.translatable("permalan.enable.not_ready")
        }
        val now = System.currentTimeMillis()
        if (HostController.isHosting() || now - lastEnableMillis < ENABLE_DEBOUNCE_MILLIS) {
            return Component.translatable("permalan.enable.busy")
        }
        lastEnableMillis = now
        // Typed in chat: open after the chat screen has closed, or closing it would replace the wizard.
        dev.hopline.client.HoplineClient.openNextTick { mc.show(SetupIntroScreen(null, id, store)) }
        return Component.translatable("permalan.enable.opening")
    }

    @JvmStatic
    fun status(): Component {
        val id = currentLevelId() ?: return Component.translatable("permalan.enable.no_world")
        val binding = store.binding(id) ?: return Component.translatable("permalan.status.not_permanent")
        val label = store.account(binding.accountId)?.label ?: "?"
        return Component.translatable("permalan.status.permanent", label, id)
    }

    @JvmStatic
    fun openStatus() {
        dev.hopline.client.HoplineClient.openNextTick { dev.hopline.client.status.HoplineStatus.open(null) }
    }

    @JvmStatic
    fun syncNow(): Component {
        return if (HostController.syncNowAsync()) {
            Component.translatable("permalan.host.sync_started")
        } else {
            Component.translatable("permalan.host.not_hosting")
        }
    }

    @JvmStatic
    fun isPermanentWorld(server: IntegratedServer): Boolean {
        return try {
            val id = (server as MinecraftServerAccessor).storageSource.levelId
            store.binding(id) != null
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun postponeSave(server: MinecraftServer): Boolean = server is IntegratedServer && HostController.postponeSave(server)

    @JvmStatic
    fun onServerSaved(server: MinecraftServer, suppressLog: Boolean, flush: Boolean, force: Boolean) {
        if (server is IntegratedServer) {
            HostController.onServerSaved(server)
        }
    }

    /** Drops the cloud icon and the last exit error of the world session that showed them. */
    @JvmStatic
    fun resetWorldSession() {
        CloudIndicator.reset()
        ExitSync.lastExitError = null
    }

    @JvmStatic
    fun allowStopNow() {
        allowingStop = true
    }

    @JvmStatic
    fun shouldDeferStop(mc: Minecraft): Boolean {
        if (allowingStop) return false
        if (dev.permalan.handoff.Seamless.delaysClosing()) return true
        if (dev.permalan.handoff.HandoffSuccessor.delaysClosing()) return true
        if (dev.permalan.handoff.HandoffHost.tryLeave(mc, quit = true)) return true
        val hosting = HostController.isHosting()
        val sync = ExitSync.snapshot()
        val syncingExit = sync.running
        val alreadyDeferred = sync.quitAfterSync
        if (!hosting && !syncingExit && !alreadyDeferred) {
            return false
        }
        if (!alreadyDeferred) {
            ExitSync.quitAfterSync = true
            if (mc.level != null) {
                mc.leaveWorld(MessageScreen(Component.translatable("menu.savingLevel")))
            }
            if (!ExitSync.running) {
                ExitSync.quitAfterSync = false
                ExitSync.consumeFinished()
                allowingStop = true
                return false
            }
            if (mc.currentScreen !is CloudSaveScreen) {
                mc.show(CloudSaveScreen(null))
            }
        }
        return true
    }

    @JvmStatic
    fun onServerStopped(server: IntegratedServer) {
        lanPorts.clear()
        dev.permalan.handoff.SuccessorService.reset()
        dev.hopline.players.HoplineIdentity.deactivate()
        if (ActiveJoin.current()?.role == ActiveJoin.ROLE_HOST) {
            ActiveJoin.clear()
        }
        HostController.onServerStopped(server)
    }

    /**
     * In a permanent world the host changes between accounts, but level.dat keeps the player of
     * whoever hosted last. Vanilla and some mods (character mods, for example) hand that player to
     * whoever opens the world, so a new host would inherit the previous host's inventory and position.
     * Every player is also saved under playerdata/<uuid>.dat, so the level.dat copy is not needed.
     */
    private fun dropLevelDatPlayer(server: IntegratedServer) {
        try {
            val data = server.worldData
            //? if >=26.1 {
            /*if (data is net.minecraft.world.level.storage.PrimaryLevelData && data.singlePlayerUUID != null) {
                (data as dev.permalan.mixin.PrimaryLevelDataAccessor).`permalan$setSinglePlayerUUID`(null)
                PermaLan.LOG.info("Ignoring the last host remembered in level.dat of a permanent world")
            }
            *///?} else {
            if (data is net.minecraft.world.level.storage.PrimaryLevelData && data.loadedPlayerTag != null) {
                (data as dev.permalan.mixin.PrimaryLevelDataAccessor).`permalan$setLoadedPlayerTag`(null)
                PermaLan.LOG.info("Ignoring the host player stored in level.dat of a permanent world")
            }
            //?}
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Could not drop the level.dat player: {}", e.toString())
        }
    }

    /**
     * A world made permanent while it is open never went through [onIntegratedServerCreated], so its
     * identity registry is not active and the players already inside (the host above all) are not
     * recorded. Without that, the host joining later as a guest of an offline-mode world arrives with
     * an offline UUID and is treated as a new player, losing their inventory and position.
     */
    @JvmStatic
    fun activateIdentitiesAfterEnable(server: IntegratedServer) {
        if (dev.hopline.players.HoplineIdentity.activeRegistry() == null) {
            onIntegratedServerCreated(server)
        }
        val registry = dev.hopline.players.HoplineIdentity.activeRegistry() ?: return
        val profiles = server.playerList.players.map { it.gameProfile }
        val t = Thread({
            for (profile in profiles) {
                try {
                    val premium = dev.hopline.players.HoplineIdentity.isPremium(server, profile)
                    val canonical = registry.seedHost(profile, premium)
                    PermaLan.LOG.info("Recorded {} in the identity registry after enabling (same UUID: {})", profile.name, canonical.id == profile.id)
                } catch (e: Throwable) {
                    PermaLan.LOG.warn("Could not record {} in the identity registry: {}", profile.name, e.toString())
                }
            }
        }, "PermaLAN-IdentitySeed")
        t.isDaemon = true
        t.start()
    }

    /**
     * Called from IntegratedServerMixin at the end of the IntegratedServer constructor, before any player logs in.
     * For a PermaLAN-bound world it activates the per-world identity registry, so every login (the host's own
     * included) is remapped to the player's stable UUID for this world. See IDENTITY_SPEC.md.
     */
    @JvmStatic
    fun onIntegratedServerCreated(server: IntegratedServer) {
        if (dev.permalan.replica.ShadowServer.isCreating()) return
        dev.permalan.compat.WorldgenAtStart.beforeWorld()
        SlowSaveHint.end() // in case the previous server never reached onServerStopped
        // Any world opened locally starts a new session.
        resetWorldSession()
        try {
            val levelId = (server as MinecraftServerAccessor).storageSource.levelId
            val binding = store.binding(levelId) ?: return
            dropLevelDatPlayer(server)
            val cloudId = binding.cloudId ?: return
            val account = store.account(binding.accountId) ?: return
            val registry = dev.hopline.players.IdentityRegistry(dev.permalan.cloud.CloudPlayerDataStore(dev.permalan.cloud.Backends.forWorld(account, cloudId), cloudId))
            dev.hopline.players.HoplineIdentity.activate(levelId, registry)
            registry.loadAsync()
        } catch (e: Exception) {
            PermaLan.LOG.warn("PermaLAN identity registry not activated: {}", e.message)
        }
    }
}
