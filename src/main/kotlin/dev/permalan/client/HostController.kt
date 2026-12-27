// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.compat.MessageScreen
import dev.hopline.compat.playerListOrNull
import dev.hopline.compat.chatMessage
import dev.hopline.compat.overlayMessage
import dev.hopline.compat.leaveWorld
import dev.hopline.compat.isOwner
import dev.hopline.compat.copyClick
import dev.hopline.compat.showTextHover
import dev.hopline.compat.show
import dev.hopline.compat.mcVersionName
import dev.permalan.PermaLan
import dev.permalan.client.ui.CloudIndicator
import dev.permalan.client.ui.DriveBrokerDownScreen
import dev.permalan.client.ui.LeaseLostScreen
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.host.HostEvent
import dev.permalan.handoff.HandoffHost
import dev.permalan.host.HostSession
import dev.permalan.host.LiveWorldCopy
import dev.permalan.host.ServerStallWatch
import dev.permalan.host.SyncSkippedException
import dev.permalan.invite.InviteCodec
import dev.permalan.lease.Holder
import dev.permalan.lease.Transport
import dev.permalan.mixin.MinecraftServerAccessor
import dev.hopline.p2p.P2pHost
import dev.hopline.p2p.P2pSessionStats
import dev.hopline.skins.SkinService
import dev.permalan.cloud.CloudPlayerDataStore
import dev.permalan.world.toSkinSettings
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.WorldSettle
import dev.permalan.replica.ForeignChunks
import dev.hopline.transport.HostTransports
import net.minecraft.ChatFormatting
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.storage.LevelResource
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class PlayerInfo(val name: String, val via: String, val rttMs: Int? = null)

data class SettingsContext(val backend: StorageBackend?, val cloudId: String?, val server: IntegratedServer?)

data class StatusSnapshot(
    val hosting: Boolean,
    val worldName: String?,
    val holderName: String?,
    val generation: Long?,
    val lastSyncMillis: Long?,
    val lastSyncBytes: Long?,
    val nextSyncInMillis: Long?,
    val syncing: Boolean,
    val transports: List<Transport>,
    val players: List<PlayerInfo>,
    val provider: String?,
    val lastError: String?,
    val p2pPeers: List<String> = emptyList(),
    val p2pStarting: Boolean = false,
)

object HostController {
    private const val LEASE_LOST_KICK_DELAY_MILLIS = 3_000L
    private const val CLOSING_PUBLISH_WAIT_MILLIS = 3_000L
    private const val KOFI_URL = "https://ko-fi.com/lxgnzlz05"
    private val lock = Any()
    private val ignoringOwnSave = ThreadLocal.withInitial { false }
    private const val STALL_CHECK_INTERVAL_MILLIS = 1_000L
    private const val COMING_IN_MILLIS = 15_000L
    private const val STALL_FRAMES = 6

    /** Per hosted server (1.3.2): the live world copier and the Server thread stall watch. */
    private class ServerHelpers(
        val server: IntegratedServer,
        val liveCopy: LiveWorldCopy,
        val stallWatchExec: ScheduledExecutorService,
    ) {
        @Volatile var stopping: Boolean = false
    }

    @Volatile
    private var helpers: ServerHelpers? = null

    private var currentServer: IntegratedServer? = null
    private var currentLevelId: String? = null
    private var currentWorldName: String? = null
    private var currentSession: HostSession? = null
    private var currentTransports: HostTransports? = null
    private var currentP2pHost: P2pHost? = null
    private var currentP2pTransport: Transport? = null
    private var currentP2pStarting: Boolean = false
    private var currentBackend: StorageBackend? = null
    private var currentCloudId: String? = null
    private var currentProvider: String? = null
    private var starting: Boolean = false

    @Volatile
    private var lastSyncMillis: Long? = null

    @Volatile
    private var lastSyncBytes: Long? = null

    @Volatile
    private var lastGeneration: Long? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var syncing: Boolean = false

    @Volatile
    var priorityHosts: List<String> = emptyList()

    /** Whether the next host keeps a copy of this world. Otherwise it always goes through the cloud. */
    @Volatile
    var fastHandoff: Boolean = true

    /** The mods this world's settings say not to compare. */
    @Volatile
    var ignoredMods: List<String> = emptyList()

    /** What [startFor] builds before it claims the hosting slot. */
    private class HostStart(
        val account: dev.permalan.config.CloudAccount,
        val mc: Minecraft,
        val backend: StorageBackend,
        val worldName: String,
        val firstUpload: AtomicBoolean,
        val consecutiveErrors: AtomicInteger,
        val session: HostSession,
    )

    fun startFor(server: IntegratedServer, levelId: String) {
        // Opening a world starts a new session: the cloud icon and the last exit error belong to the previous one.
        PermaLanClient.resetWorldSession()
        val resolved = resolveCloudAccount(levelId) ?: return
        val cloudId = resolved.first
        val start = buildHostSession(server, levelId, cloudId, resolved.second)
        val session = start.session

        val port = PermaLanClient.lanPort(levelId)
        val left = prepared
        prepared = null
        val ready = left?.takeIf { it.levelId == levelId && it.port == port }
        if (ready == null) left?.stop()
        val transports = createTransports(port, levelId, session, ready)

        if (!claimHosting(server, levelId, cloudId, start, transports)) {
            ready?.stop()
            return
        }

        val pending = ready?.pending()
        val p2p = if (pending == null) ready?.p2p() else null
        if (p2p != null) {
            synchronized(lock) {
                currentP2pHost = p2p.first
                currentP2pTransport = p2p.second
            }
        }
        transports?.start()
        if (ready != null) session.updateTransports(ready.transports())
        if (p2p == null) startP2pHostAsync(start.mc, start.backend, cloudId, port, session, transports, pending)

        startSessionAsync(
            server, levelId, cloudId, start.mc, start.backend, start.worldName,
            start.firstUpload, start.consecutiveErrors, session, ready,
        )
    }

    /** Resolves the world's cloud id and its account; null when hosting must not start. */
    private fun resolveCloudAccount(levelId: String): Pair<String, dev.permalan.config.CloudAccount>? {
        val store = PermaLanClient.store
        val binding = store.ensureCloudId(levelId) ?: return null
        val cloudId = binding.cloudId ?: return null
        val account = store.account(binding.accountId)
        if (account == null) {
            PermaLan.LOG.error("Cloud account '{}' not found for world '{}'", binding.accountId, levelId)
            showChat(Component.translatable("permalan.host.error", "Account not found"))
            return null
        }
        return cloudId to account
    }

    private fun buildHostSession(
        server: IntegratedServer,
        levelId: String,
        cloudId: String,
        account: dev.permalan.config.CloudAccount,
    ): HostStart {
        val mc = Minecraft.getInstance()
        val backend = Backends.forWorld(account, cloudId)
        val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)
        val worldDir = (server as MinecraftServerAccessor).storageSource.getLevelPath(LevelResource.ROOT)
        val self = Holder(mc.user.profileId.toString(), mc.user.name)
        val mcVersion = mcVersionName()
        val modsHash = PermaLan.modsHash()
        val worldName = server.worldData.levelName.ifBlank { levelId }
        val firstUpload = AtomicBoolean(true)
        val consecutiveErrors = AtomicInteger(0)
        val liveCopy = startServerHelpers(server, worldDir).liveCopy
        server.execute { dev.permalan.compat.ModBackups.opened(server, levelId, cacheDir) }

        val session = HostSession(
            backend = backend,
            cloudId = cloudId,
            self = self,
            modsHash = modsHash,
            mcVersion = mcVersion,
            cacheDir = cacheDir,
            prepareStaging = { staging, freshSave -> prepareStaging(server, worldDir, liveCopy, staging, freshSave) },
            events = { event -> handleEvent(event, firstUpload, consecutiveErrors, levelId, worldName) },
            modList = PermaLan.worldModList(),
            uploadIntervalMillis = uploadIntervalMillis(mc, cloudId),
        )
        return HostStart(account, mc, backend, worldName, firstUpload, consecutiveErrors, session)
    }

    private fun createTransports(port: Int?, levelId: String, session: HostSession, ready: PreparedHost?): HostTransports? {
        var transports: HostTransports? = null
        if (port == null) {
            PermaLan.LOG.warn("No LAN port recorded for world '{}'; skipping transport discovery", levelId)
        } else {
            val onChange = { list: List<Transport> ->
                val p2p = synchronized(lock) {
                    if (currentSession === session) currentP2pTransport else null
                }
                session.updateTransports(mergeP2pTransport(list, p2p))
            }
            transports = ready?.adopt(onChange) ?: HostTransports(port, onChange)
        }
        return transports
    }

    /** Publishes the new session as current; false when another start or session is already active. */
    private fun claimHosting(
        server: IntegratedServer,
        levelId: String,
        cloudId: String,
        start: HostStart,
        transports: HostTransports?,
    ): Boolean {
        val account = start.account
        val worldName = start.worldName
        val session = start.session
        val backend = start.backend
        synchronized(lock) {
            if (starting || currentSession?.active == true) {
                return false
            }
            starting = true
            currentServer = server
            currentLevelId = levelId
            currentWorldName = worldName
            currentSession = session
            currentTransports = transports
            currentP2pHost = null
            currentP2pTransport = null
            currentP2pStarting = false
            currentBackend = backend
            currentCloudId = cloudId
            currentProvider = account.label.ifBlank { account.provider }
            lastSyncMillis = null
            lastSyncBytes = null
            lastGeneration = null
            lastError = null
            syncing = false
        }
        return true
    }

    private fun startP2pHostAsync(
        mc: Minecraft,
        backend: StorageBackend,
        cloudId: String,
        port: Int?,
        session: HostSession,
        transports: HostTransports?,
        started: Pair<P2pHost, java.util.concurrent.Future<Transport?>>? = null,
    ) {
        if (port == null) return
        val claimed = synchronized(lock) {
            if (currentSession !== session) {
                false
            } else {
                currentP2pStarting = true
                true
            }
        }
        if (!claimed) return
        Thread({
            try {
                val p2pStartNanos = System.nanoTime()
                val stillSame = started != null || synchronized(lock) { currentSession === session }
                if (stillSame) {
                    val keyFile = mc.gameDirectory.toPath().resolve("permalan").resolve("p2p-key")
                    val p2pHost = started?.first
                        ?: P2pHost(dev.permalan.cloud.StorageSignalStore(backend), cloudId, port, keyFile, useUpnp = true)
                    val p2pTransport = try {
                        if (started != null) started.second.get() else p2pHost.start()
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Failed to start P2P host: {}", e.message)
                        null
                    }
                    val keep = synchronized(lock) {
                        if (currentSession === session && p2pTransport != null) {
                            currentP2pHost = p2pHost
                            currentP2pTransport = p2pTransport
                            true
                        } else {
                            false
                        }
                    }
                    if (!keep) {
                        p2pHost.stop()
                    } else {
                        PermaLan.LOG.info("P2P host ready in {} ms", (System.nanoTime() - p2pStartNanos) / 1_000_000)
                        session.updateTransports(mergeP2pTransport(transports?.current() ?: emptyList(), p2pTransport))
                    }
                }
            } finally {
                synchronized(lock) { if (currentSession === session) currentP2pStarting = false }
            }
        }, "PermaLAN-P2PStart").apply { isDaemon = true }.start()
    }

    private fun startSessionAsync(
        server: IntegratedServer,
        levelId: String,
        cloudId: String,
        mc: Minecraft,
        backend: StorageBackend,
        worldName: String,
        firstUpload: AtomicBoolean,
        consecutiveErrors: AtomicInteger,
        session: HostSession,
        ready: PreparedHost?,
    ) {
        Thread({
            var started = false
            try {
                // A move to another main cloud runs first, before anything holds an etag of the old one.
                (backend as? dev.permalan.cloud.StripedBackend)?.let {
                    // Follow a move made by another client since this game session first opened the world.
                    runCatching { it.recheckRedirect() }
                    runPendingMove(mc, it, cloudId, levelId)
                    // The status screen names the cloud the world lives in now.
                    it.movedLabel?.let { label -> synchronized(lock) { if (currentSession === session) currentProvider = label } }
                }

                // Apply the world settings BEFORE session.start() publishes the routes: until then the
                // integrated server is in online mode, and a guest arriving in that window with a
                // non-premium account is dropped at login (offline-mode worlds).
                val settingsNanos = System.nanoTime()
                val settings = try {
                    val (fresh, _) = dev.permalan.world.WorldSettingsStore.read(backend, cloudId)
                    dev.permalan.world.WorldSettingsStore.writeCache(mc.gameDirectory.toPath(), cloudId, fresh)
                    fresh
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to load world settings, using the cached copy: {}", e.message)
                    dev.permalan.world.WorldSettingsStore.readCache(mc.gameDirectory.toPath(), cloudId)
                }
                try {
                    priorityHosts = settings.priorityHosts
                    fastHandoff = settings.fastHandoff
                    ignoredMods = settings.ignoredMods
                    server.submit { dev.permalan.world.WorldSettingsApplier.apply(server, settings) }.join()
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to apply world settings: {}", e.message)
                }
                PermaLan.LOG.info("World settings applied in {} ms", (System.nanoTime() - settingsNanos) / 1_000_000)

                ready?.settled?.invoke()
                val startNanos = System.nanoTime()
                started = session.start()
                PermaLan.LOG.info("Host session start took {} ms (started={})", (System.nanoTime() - startNanos) / 1_000_000, started)
                if (started && session.active) {
                    server.execute { SkinService.start(server, CloudPlayerDataStore(backend, cloudId), settings.toSkinSettings()) }
                    // The cloud is behind by what was played since the previous host's last upload.
                    if (ready != null) syncOnceAllAreIn(server, session, ready.guests)
                }
            } catch (e: Exception) {
                PermaLan.LOG.error("Failed to start PermaLAN host session", e)
                if (DriveProblems.isBrokerDown(e)) {
                    mc.execute {
                        mc.show(
                            DriveBrokerDownScreen(null, levelId, cloudId) {
                                HostController.startFor(server, levelId)
                            },
                        )
                    }
                }
                handleEvent(
                    HostEvent.Error(e.message ?: e.javaClass.simpleName),
                    firstUpload,
                    consecutiveErrors,
                    levelId,
                    worldName,
                )
            } finally {
                var failedTransports: HostTransports? = null
                var failedP2p: P2pHost? = null
                val stoppedEarly = synchronized(lock) {
                    starting = false
                    if (currentSession !== session) {
                        true
                    } else {
                        if (!started || !session.active) {
                            currentSession = null
                            currentServer = null
                            currentLevelId = null
                            currentWorldName = null
                            currentBackend = null
                            currentCloudId = null
                            currentProvider = null
                            failedTransports = currentTransports
                            currentTransports = null
                            failedP2p = currentP2pHost
                            currentP2pHost = null
                            currentP2pTransport = null
                            currentP2pStarting = false
                            priorityHosts = emptyList()
                            fastHandoff = true
                            ignoredMods = emptyList()
                        }
                        false
                    }
                }
                failedP2p?.stop()
                failedTransports?.stop()
                if (stoppedEarly && started) {
                    session.stop(finalSync = false)
                }
            }
        }, "PermaLAN-Start").apply { isDaemon = true }.start()
    }

    /**
     * Moves world [cloudId] to the main cloud chosen in the Clouds screen, if a move is pending.
     * Holds the world's lease in the old cloud while copying (heartbeating it), leaves `moved.json`
     * there for old invites, rebinds the world, then points [striped] at the new cloud. On any
     * failure the world keeps its old cloud, the move stays pending and the player is told.
     */
    private fun runPendingMove(mc: Minecraft, striped: dev.permalan.cloud.StripedBackend, cloudId: String, levelId: String) {
        val store = PermaLanClient.store
        val targetId = store.pendingMove(cloudId) ?: return
        val target = store.account(targetId)
        if (target == null) {
            store.setPendingMove(cloudId, null)
            return
        }
        val old = striped.mainBackend()
        val newMain = Backends.create(target)
        val self = Holder(mc.user.profileId.toString(), mc.user.name)
        val lease = dev.permalan.lease.LeaseManager(old, "worlds/$cloudId/lease.json", self)
        when (val r = lease.claimForStart(PermaLan.modsHash(), mcVersionName())) {
            is dev.permalan.lease.AcquireResult.Acquired -> if (dev.permalan.world.StopPermanence.isDeleted(r.lease.head)) {
                // Deleted on another computer. In the new cloud it would look as if it had never been uploaded.
                runCatching { lease.release() }
                store.setPendingMove(cloudId, null)
                return
            }
            is dev.permalan.lease.AcquireResult.HeldBy -> {
                showChat(Component.translatable("permalan.clouds.move.busy", r.lease.holder?.name ?: "?"))
                return
            }
            else -> {
                showChat(Component.translatable("permalan.clouds.move.failed", "lease"))
                return
            }
        }
        val heartbeat = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "PermaLAN-move-lease").apply { isDaemon = true }
        }
        try {
            heartbeat.scheduleAtFixedRate({ runCatching { lease.heartbeat() } }, 20, 20, java.util.concurrent.TimeUnit.SECONDS)
            showChat(Component.translatable("permalan.clouds.move.started", target.label))
            val moved = dev.permalan.cloud.MovedTo(target.provider, target.appKey, target.refreshToken, target.label, System.currentTimeMillis())
            // The action bar fades after a few seconds and one big pack can take a minute: repeat the
            // latest progress until the move ends.
            val lastProgress = java.util.concurrent.atomic.AtomicReference<Component?>(null)
            heartbeat.scheduleAtFixedRate({ lastProgress.get()?.let { showOverlay(it) } }, 2, 2, java.util.concurrent.TimeUnit.SECONDS)
            dev.permalan.cloud.WorldMover.move(old, newMain, cloudId, moved) { done, total ->
                if (total > 0) {
                    val c = Component.translatable("permalan.clouds.move.progress", done, total)
                    lastProgress.set(c)
                    showOverlay(c)
                }
            }
            lastProgress.set(null)
            store.bindRemote(levelId, target.id, cloudId)
            store.setPendingMove(cloudId, null)
            striped.redirectTo(newMain, target.label.ifBlank { target.provider })
            showChat(Component.translatable("permalan.clouds.move.done", target.label))
        } catch (e: Exception) {
            PermaLan.LOG.error("Moving world {} to another cloud failed", cloudId, e)
            showChat(Component.translatable("permalan.clouds.move.failed", e.message ?: e.javaClass.simpleName))
        } finally {
            heartbeat.shutdownNow()
            // The old cloud's lease is released either way: the session takes it again (old cloud)
            // or takes a fresh one in the new cloud.
            runCatching { lease.release() }
        }
    }

    class HandoffContext(val session: HostSession, val cloudId: String, val worldName: String)

    /** What passing the hosted world on needs, or null while no session is active. */
    fun handoffContext(): HandoffContext? = synchronized(lock) {
        val session = currentSession?.takeIf { it.active } ?: return null
        HandoffContext(session, currentCloudId ?: return null, currentWorldName ?: return null)
    }

    /** Routes opened before the world: the other players are already finding their way to them. */
    class PreparedHost(
        val levelId: String,
        val port: Int,
        private val p2pHost: P2pHost,
        /** What it offers, once it knows: it takes seconds to find out. Null inside when it does not work here. */
        val offered: java.util.concurrent.CompletableFuture<Transport?>,
        /** Blocks until nobody else touches the lease for this player. */
        val settled: () -> Unit,
    ) {
        /** Those who were in the world with the old host, and are on their way. */
        @Volatile
        var guests: Set<java.util.UUID> = emptySet()

        @Volatile
        private var onChange: (List<Transport>) -> Unit = {}
        private val direct = HostTransports(port) { onChange(it) }

        fun start() = direct.start()

        fun transports(): List<Transport> = mergeP2pTransport(direct.current(), offered.getNow(null))

        fun adopt(onChange: (List<Transport>) -> Unit): HostTransports {
            this.onChange = onChange
            return direct
        }

        fun p2p(): Pair<P2pHost, Transport>? = offered.getNow(null)?.let { p2pHost to it }

        /** The one that is still starting, and its offer. */
        fun pending(): Pair<P2pHost, java.util.concurrent.Future<Transport?>>? = if (offered.isDone) null else p2pHost to offered

        fun stop() {
            offered.whenComplete { _, _ -> p2pHost.stop() }
            direct.stop()
        }
    }

    /** Set when this player takes over a world being played; used by the next [startFor] of that world. */
    @Volatile
    var prepared: PreparedHost? = null

    fun isHosting(): Boolean = synchronized(lock) {
        currentSession?.active == true || starting
    }

    /** Finds out now whether the world still belongs to this player, instead of with the next sign of life. */
    fun checkLease() {
        synchronized(lock) { currentSession }?.checkLease()
    }

    fun isSessionActive(): Boolean = synchronized(lock) {
        currentSession?.active == true
    }

    /** The world setting (5/10/15 min), unless [dev.permalan.DevFlags.UPLOAD_INTERVAL_SECONDS] forces another. */
    private fun uploadIntervalMillis(mc: Minecraft, cloudId: String): Long {
        dev.permalan.DevFlags.uploadIntervalMillis()?.let {
            PermaLan.LOG.warn("Upload interval forced to {} s by -D{}", it / 1000, dev.permalan.DevFlags.UPLOAD_INTERVAL_SECONDS)
            return it
        }
        val minutes = try {
            dev.permalan.world.WorldSettingsStore.readCache(mc.gameDirectory.toPath(), cloudId).uploadIntervalMinutes
        } catch (e: Exception) {
            5
        }
        return minutes.coerceIn(1, 60) * 60_000L
    }

    fun settingsContext(): SettingsContext = synchronized(lock) {
        SettingsContext(currentBackend, currentCloudId, currentServer)
    }

    fun onServerSaved(server: IntegratedServer) {
        HandoffHost.saved()
        if (ignoringOwnSave.get()) return
        val session = synchronized(lock) {
            if (currentServer === server) currentSession else null
        } ?: return
        session.onWorldSaved()
    }

    @JvmStatic
    fun onServerStopping(server: IntegratedServer) {
        // Runs on the Server thread at the start of stopServer(). First of all, the shutdown save must
        // never find chunk saving paused by a copy still in progress (its resume task may never run now).
        HandoffHost.serverStopping()
        dev.permalan.compat.ModBackups.closing(server)
        helpers?.takeIf { it.server === server }?.let {
            it.stopping = true
            it.liveCopy.resumeNowOnServerThread()
        }
        val active = synchronized(lock) {
            currentServer === server && (currentSession?.active == true || starting)
        }
        if (!active) return
        // A hosted permanent world: if this save is slow, the "Saving world" screen says so.
        SlowSaveHint.begin()
        // From here on only the final upload, after stopServer() has written everything, may copy the
        // world: automatic uploads raced the slow shutdown save in the Xtroz98 log.
        val leaving = synchronized(lock) { currentSession }
        leaving?.pausePeriodicUploads()
        if (leaving?.handedOff == true) return // the game goes on with the next host
        val playerList = server.playerListOrNull ?: return
        val hasGuests = playerList.players.any { !isOwner(server, it) }
        if (hasGuests) {
            playerList.broadcastSystemMessage(Component.translatable("permalan.handoff.host_leaving"), false)
            // B46: publish "closing" before the players are kicked, so their first lease read already
            // says the host is saving. Bounded wait: the server is stopping anyway.
            val session = synchronized(lock) { currentSession }
            if (session != null) {
                val t = Thread({ session.publishClosing() }, "PermaLAN-Closing").apply { isDaemon = true }
                t.start()
                try {
                    t.join(CLOSING_PUBLISH_WAIT_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    fun onServerStopped(server: IntegratedServer) {
        SlowSaveHint.end()
        stopServerHelpers(server)
        val (sessionToStop, transportsToStop, p2pToStop) = synchronized(lock) {
            if (currentServer !== server) return
            val session = currentSession
            val transports = currentTransports
            val p2p = currentP2pHost
            currentSession = null
            currentServer = null
            currentLevelId = null
            currentWorldName = null
            currentTransports = null
            currentP2pHost = null
            currentP2pTransport = null
            currentP2pStarting = false
            currentBackend = null
            currentCloudId = null
            currentProvider = null
            syncing = false
            priorityHosts = emptyList()
            fastHandoff = true
            ignoredMods = emptyList()
            Triple(session, transports, p2p)
        }
        p2pToStop?.stop()
        transportsToStop?.stop()
        SkinService.stop()
        if (sessionToStop?.handedOff == true) {
            sessionToStop.finishHandedOff()
            PermaLanClient.resetWorldSession()
        } else if (sessionToStop != null && sessionToStop.active) {
            ExitSync.begin()
            sessionToStop.stopAsync {
                // Only the final outcome speaks: attempts that will be retried stayed silent,
                // and the one toast is posted from here when all attempts failed.
                val exitError = ExitSync.lastExitError
                ExitSync.complete()
                if (exitError != null) {
                    CloudIndicator.exitFailure(exitError)
                }
            }
        } else {
            // The session ended without an exit sync: nothing of it may outlive the world.
            sessionToStop?.stop(finalSync = false)
            PermaLanClient.resetWorldSession()
        }
    }

    fun inviteChatLine(): Component? = inviteLine()

    /** Level id the invite is built from (same condition as [inviteLine]), or null. In-memory only, no disk IO. */
    fun inviteLevelId(): String? = synchronized(lock) {
        if (currentSession?.active == true || starting) currentLevelId else null
    }

    fun inviteText(): String? {
        val (levelId, worldName) = synchronized(lock) {
            if (currentSession?.active == true || starting) {
                currentLevelId to currentWorldName
            } else {
                null to null
            }
        }
        if (levelId == null || worldName == null) return null
        val invite = PermaLanClient.store.inviteFor(levelId, worldName) ?: return null
        return InviteCodec.encode(invite)
    }

    fun statusSnapshot(): StatusSnapshot {
        val state = synchronized(lock) {
            SnapshotState(
                session = currentSession,
                server = currentServer,
                worldName = currentWorldName,
                transports = mergeP2pTransport(currentTransports?.current() ?: emptyList(), currentP2pTransport),
                provider = currentProvider,
                p2pHost = currentP2pHost,
                p2pStarting = currentP2pStarting,
            )
        }
        val session = state.session
        val server = state.server
        val hosting = session?.active == true
        val mc = Minecraft.getInstance()
        val holderName = if (hosting) mc.user.name else null
        val p2pStats = if (hosting) state.p2pHost?.stats().orEmpty() else emptyList()
        val players = if (hosting && server != null) collectPlayers(server, mc, p2pStats) else emptyList()
        val p2pPeers = if (hosting) formatP2pPeers(p2pStats) else emptyList()
        return StatusSnapshot(
            hosting = hosting,
            worldName = state.worldName,
            holderName = holderName,
            generation = lastGeneration ?: session?.currentGeneration(),
            lastSyncMillis = lastSyncMillis,
            lastSyncBytes = lastSyncBytes,
            nextSyncInMillis = if (hosting) session.nextSyncInMillis() else null,
            syncing = hosting && syncing,
            transports = state.transports,
            players = players,
            provider = if (hosting) state.provider else null,
            lastError = lastError,
            p2pPeers = p2pPeers,
            p2pStarting = hosting && state.p2pStarting,
        )
    }

    fun fetchFreeSpace(callback: (freeBytes: Long?, totalBytes: Long?) -> Unit) {
        val backend = synchronized(lock) { currentBackend }
        val mc = Minecraft.getInstance()
        if (backend == null) {
            mc.execute { callback(null, null) }
            return
        }
        Thread({
            val (free, total) = try {
                val quota = backend.quota()
                quota.freeBytes to quota.totalBytes
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to fetch cloud quota: {}", e.message)
                null to null
            }
            mc.execute { callback(free, total) }
        }, "PermaLAN-Quota").apply { isDaemon = true }.start()
    }

    fun inviteLine(): Component? {
        val (levelId, worldName) = synchronized(lock) {
            if (currentSession?.active == true || starting) {
                currentLevelId to currentWorldName
            } else {
                null to null
            }
        }
        if (levelId == null || worldName == null) return null
        return buildInviteComponent(levelId, worldName)
    }

    fun addressLines(): List<Component> {
        val transports = synchronized(lock) {
            if (currentSession?.active == true || starting) currentTransports else null
        } ?: return emptyList()
        val list = transports.current()
        if (list.isEmpty()) return emptyList()
        return buildList {
            add(Component.translatable("permalan.net.list_header"))
            for (t in list) {
                add(Component.translatable("permalan.net.list_entry", t.type, t.addr))
            }
        }
    }

    /** For the copy the server saves the world and stands still meanwhile, which whoever is coming in would have to wait for. */
    private fun syncOnceAllAreIn(server: IntegratedServer, session: HostSession, guests: Set<java.util.UUID>) {
        Thread({
            val since = System.nanoTime()
            val missing = java.util.function.Supplier { guests.any { server.playerList.getPlayer(it) == null } }
            while (session.active && guests.isNotEmpty() && (System.nanoTime() - since) / 1_000_000 < COMING_IN_MILLIS) {
                // A server that does not get round to answering has not let them in either.
                if (!runCatching { server.submit(missing).get(1, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(true)) break
                Thread.sleep(200)
            }
            if (session.active) session.syncIfIdle()
        }, "PermaLAN-Sync").apply { isDaemon = true }.start()
    }

    fun syncNowAsync(): Boolean {
        val session = synchronized(lock) {
            val s = currentSession
            if (s != null && s.active) s else null
        } ?: return false

        Thread({
            // Never queues behind a running upload (1.3.2).
            session.syncIfIdle()
        }, "PermaLAN-Sync").apply { isDaemon = true }.start()
        return true
    }

    /** World files that are damaged on disk themselves (B53): uploaded as they are, but logged. */
    private fun logMirrorWarnings(stats: StagingMirror.MirrorStats) {
        for (w in stats.warnings) PermaLan.LOG.warn("World snapshot: {}", w)
    }

    /**
     * Starts the live copier and the stall watch for [server], replacing those of an earlier start.
     * The watch only reads the tick counter and, during a stall, the Server thread's stack.
     */
    private fun startServerHelpers(server: IntegratedServer, worldDir: Path): ServerHelpers {
        helpers?.let { if (it.server === server) return it else it.stallWatchExec.shutdownNow() }
        val liveCopy = LiveWorldCopy(
            runOnServer = { r -> server.submit(r) },
            // Non-flushing, like vanilla autosave: chunks go to Minecraft's IO worker and the Server
            // thread carries on; a flushing save waited 7 min for a slow disk on the Server thread.
            saveWorld = {
                ignoringOwnSave.set(true)
                try {
                    HandoffHost.save { server.saveEverything(true, false, false) }
                } finally {
                    ignoringOwnSave.set(false)
                }
            },
            pauseSaving = {
                dev.permalan.replica.SkippedChunks.saveFinished(server)
                dev.permalan.compat.ModStores.save(server, all = true)
                val previous = IdentityHashMap<ServerLevel, Boolean>()
                for (level in server.allLevels) {
                    previous[level] = level.noSave
                    level.noSave = true
                }
                val hold = SaveHold(server)
                saveHold = hold
                val resume: () -> Unit = {
                    for ((level, prev) in previous) level.noSave = prev
                    saveHold = null
                    // A server that is stopping saves everything next anyway.
                    if (hold.missed && helpers?.takeIf { it.server === server }?.stopping != true) {
                        server.saveEverything(true, false, false)
                    }
                }
                resume
            },
            settle = {
                // Stop waiting once the server stops: its own save keeps the files busy, and the
                // final upload (which waits for this sync's lock) copies them afterwards.
                val stopping = { helpers.let { it == null || it.server !== server || it.stopping } }
                val chunks = if (ForeignChunks.present) {
                    listOf(ForeignChunks.written(server))
                } else {
                    dev.permalan.replica.RegionHooks.workers(worldDir).values.map { it.synchronize(false) }
                }
                val data = listOfNotNull(dev.permalan.replica.BackgroundSaves.pending(server))
                val written = chunks.isNotEmpty() && WorldSettle.awaitWritten(chunks + data, stopping)
                WorldSettle(
                    lastWrite = { WorldSettle.scan(worldDir) },
                    // Minecraft has said that it is done: a moment is enough to notice somebody else who writes there.
                    quietMillis = if (written) WorldSettle.WRITTEN_QUIET_MILLIS else WorldSettle.DEFAULT_QUIET_MILLIS,
                    cancelled = stopping,
                ).await()
            },
        )
        val exec = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "PermaLAN-StallWatch").apply { isDaemon = true }
        }
        val h = ServerHelpers(server, liveCopy, exec)
        val watch = ServerStallWatch(
            tickCount = { server.tickCount },
            paused = { Minecraft.getInstance().isPaused },
            permalanOnServerThread = { permalanOnServerThread(server, liveCopy) },
            serverThreadFrames = { serverThreadFrames(server) },
            warn = { msg ->
                PermaLan.LOG.warn(if (h.stopping) "$msg (the server is stopping and saving the world)" else msg)
            },
        )
        exec.scheduleWithFixedDelay(
            { runCatching { watch.check() } },
            STALL_CHECK_INTERVAL_MILLIS,
            STALL_CHECK_INTERVAL_MILLIS,
            TimeUnit.MILLISECONDS,
        )
        helpers = h
        return h
    }

    /** The files of the world are being copied and must not change. */
    private class SaveHold(val server: MinecraftServer) {
        var missed = false
    }

    /** Server thread only. */
    private var saveHold: SaveHold? = null

    /**
     * Server thread, before anybody saves the world. True to leave it for the moment the copy is done. Backup mods save
     * even when saving is paused, and while Minecraft replaces level.dat there is none for a moment.
     */
    @JvmStatic
    fun postponeSave(server: MinecraftServer): Boolean {
        val hold = saveHold?.takeIf { it.server === server } ?: return false
        hold.missed = true
        return true
    }

    private fun stopServerHelpers(server: IntegratedServer) {
        val h = helpers ?: return
        if (h.server !== server) return
        h.stallWatchExec.shutdownNow()
        helpers = null
    }

    /** What PermaLAN is doing on the Server thread right now, or null: its save task or any PermaLAN frame. */
    private fun permalanOnServerThread(server: IntegratedServer, liveCopy: LiveWorldCopy): String? {
        if (liveCopy.serverTaskRunning()) return "its world save for the cloud copy"
        val frame = try {
            server.runningThread.stackTrace.firstOrNull { it.className.startsWith("dev.permalan.") }
        } catch (_: Exception) {
            null
        }
        return frame?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" }
    }

    /** The Server thread's top frames, e.g. "IOWorker.store:120 <- ChunkMap.save:900", or null. */
    private fun serverThreadFrames(server: IntegratedServer): String? = try {
        server.runningThread.stackTrace.take(STALL_FRAMES)
            .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            .ifBlank { null }
    } catch (_: Exception) {
        null
    }

    private fun prepareStaging(
        server: IntegratedServer,
        worldDir: Path,
        liveCopy: LiveWorldCopy,
        staging: Path,
        freshSave: Boolean,
    ) {
        if (!server.isRunning) {
            // Halted, but stopServer() may still be writing the world (minutes on a slow disk): only the
            // final upload, which starts once the server has stopped, may copy the files.
            if (synchronized(lock) { currentServer === server }) {
                throw SyncSkippedException("the world is being saved for exit")
            }
            logMirrorWarnings(StagingMirror.mirror(worldDir, staging))
            return
        }
        // While the world is being recorded for the next host, every copy starts with a save of ours that it knows of.
        val t = liveCopy.take(freshSave && !HandoffHost.recording) {
            logMirrorWarnings(StagingMirror.mirror(worldDir, staging))
        }
        PermaLan.LOG.info(
            "World snapshot: save {} ms, waiting for the disk {} ms, copy {} ms",
            t.saveMillis, t.settleMillis, t.copyMillis,
        )
    }

    private fun handleEvent(
        event: HostEvent,
        firstUpload: AtomicBoolean,
        consecutiveErrors: AtomicInteger,
        levelId: String,
        worldName: String,
    ) {
        val debug = ClientSettings.debugMode
        val exiting = ExitSync.running
        when (event) {
            is HostEvent.SyncStarted -> {
                syncing = true
                if (!exiting) {
                    CloudIndicator.begin()
                }
            }
            is HostEvent.Progress -> {
                if (exiting) {
                    ExitSync.updateProgress(event.doneBytes, event.totalBytes)
                } else {
                    CloudIndicator.progress(event.doneBytes, event.totalBytes)
                    if (debug) {
                        val pct = if (event.totalBytes > 0) {
                            ((event.doneBytes * 100) / event.totalBytes).coerceIn(0L, 100L).toInt()
                        } else {
                            0
                        }
                        PermaLan.LOG.debug("Host upload progress: {}% ({}/{})", pct, event.doneBytes, event.totalBytes)
                        showOverlay(Component.translatable("permalan.host.progress", pct, mb(event.doneBytes), mb(event.totalBytes)))
                    }
                }
            }
            is HostEvent.Uploaded -> {
                syncing = false
                consecutiveErrors.set(0)
                lastSyncMillis = System.currentTimeMillis()
                lastSyncBytes = event.bytes
                lastGeneration = event.generation
                lastError = null
                val isFirst = firstUpload.compareAndSet(true, false)
                PermaLan.LOG.info(
                    "Host upload complete: generation={}, chunksChanged={}, bytes={}, millis={}, first={}",
                    event.generation, event.chunksChanged, event.bytes, event.millis, isFirst,
                )
                HandoffHost.committed(synchronized(lock) { currentSession }?.committedHead)
                if (!exiting) {
                    CloudIndicator.done()
                    if (debug) {
                        when {
                            event.generation == 1L ->
                                showChat(Component.translatable("permalan.host.first_upload", event.generation, mb(event.bytes)))
                            isFirst ->
                                showChat(Component.translatable("permalan.host.resumed", event.generation, mb(event.bytes)))
                            else ->
                                showOverlay(Component.translatable("permalan.host.uploaded", event.generation, event.chunksChanged, mb(event.bytes)))
                        }
                    }
                    // The invite is posted once, when the world first becomes permanent (its first
                    // upload); afterwards it comes from the PermaLAN panel or /permalan invite.
                    if (event.generation == 1L) {
                        buildInviteComponent(levelId, worldName)?.let {
                            showChat(it)
                            // A separate, one-off support line (B50): only here, after the first invite.
                            showChat(kofiLine())
                        }
                    }
                }
            }
            is HostEvent.NothingChanged -> {
                syncing = false
                consecutiveErrors.set(0)
                lastSyncMillis = System.currentTimeMillis()
                lastError = null
                PermaLan.LOG.info("Host sync: nothing changed")
                HandoffHost.committed(synchronized(lock) { currentSession }?.committedHead)
                if (!exiting) {
                    CloudIndicator.done()
                }
            }
            is HostEvent.HeldByOther -> {
                PermaLan.LOG.warn("World is currently hosted by {}", event.holderName)
                showChat(Component.translatable("permalan.host.held_by", event.holderName))
            }
            is HostEvent.Deleted -> {
                PermaLan.LOG.warn("The cloud copy of this world has been deleted; skipping host uploads")
                showChat(Component.translatable("permalan.host.deleted"))
            }
            is HostEvent.RemoteIsNewer -> {
                PermaLan.LOG.warn("Cloud has a newer version of this world; skipping host uploads")
                showChat(Component.translatable("permalan.host.remote_newer"))
            }
            is HostEvent.LeaseLost -> {
                syncing = false
                PermaLan.LOG.warn("Host lease lost; uploads stopped")
                var transportsToStop: HostTransports? = null
                var p2pToStop: P2pHost? = null
                var lostServer: IntegratedServer? = null
                var lostWorldName: String? = null
                var lostCloudId: String? = null
                synchronized(lock) {
                    if (currentSession?.active == false) {
                        lostServer = currentServer
                        lostWorldName = currentWorldName
                        lostCloudId = currentCloudId
                        currentSession = null
                        currentServer = null
                        currentLevelId = null
                        currentWorldName = null
                        currentBackend = null
                        currentCloudId = null
                        currentProvider = null
                        transportsToStop = currentTransports
                        currentTransports = null
                        p2pToStop = currentP2pHost
                        currentP2pHost = null
                        currentP2pTransport = null
                    }
                }
                p2pToStop?.stop()
                transportsToStop?.stop()
                showChat(Component.translatable("permalan.host.lease_lost"))
                kickToLeaseLostScreen(lostServer, lostWorldName, lostCloudId)
            }
            is HostEvent.ModsMismatch -> {
                val diff = event.diff
                if (diff.blocking) {
                    val missingStr = formatModSummary(diff.missing, 8)
                    PermaLan.LOG.warn("Cannot host world due to missing mods: {}", diff.missing)
                    showChat(Component.translatable("permalan.host.mods_blocking", missingStr))
                } else {
                    val extraStr = if (diff.extra.isEmpty()) "-" else formatModSummary(diff.extra, 6)
                    val changedStr = if (diff.changed.isEmpty()) {
                        "-"
                    } else {
                        formatModSummary(diff.changed.map { "${it.id} ${it.cloudVersion}→${it.localVersion}" }, 6)
                    }
                    PermaLan.LOG.warn("Mod mismatch warning: extra={}, changed={}", diff.extra, diff.changed)
                    // No chat line: the player already confirmed this on ModMismatchScreen before opening.
                }
            }
            is HostEvent.SlowDisk -> {
                // Once per session, in plain words: the interval grew so the game stays smooth.
                if (!exiting) {
                    showChat(Component.translatable("permalan.host.slow_disk", event.intervalMinutes))
                }
            }
            is HostEvent.Skipped -> {
                syncing = false
                if (!exiting) {
                    CloudIndicator.done()
                }
            }
            is HostEvent.Error -> {
                syncing = false
                lastError = event.message
                val errCount = consecutiveErrors.incrementAndGet()
                PermaLan.LOG.warn("Host upload error: {}", event.message)
                // While the exit sync runs, an attempt that will be retried must stay silent:
                // the single failure toast is posted once when all attempts are over.
                if (!exiting) {
                    CloudIndicator.fail(shortReason(event.message, 60))
                    if (debug) {
                        showChat(Component.translatable("permalan.host.error", event.message))
                    } else if (errCount == 3 || errCount % 6 == 0) {
                        showChat(Component.translatable("permalan.host.sync_failed_repeat", errCount, event.message))
                    }
                }
            }
        }
    }

    private fun collectPlayers(server: IntegratedServer, mc: Minecraft, p2pStats: List<P2pSessionStats>): List<PlayerInfo> {
        return try {
            val hostId = mc.user.profileId
            val p2pByName = p2pStats.filter { it.connected }.associateBy { it.peerName }
            // Copy to an array first: this runs on the render thread while the server thread may modify the list.
            server.playerList.players.toTypedArray().map { player ->
                val via = if (isOwner(server, player) || player.uuid == hostId) {
                    "local"
                } else {
                    classifyVia(player.connection.remoteAddress)
                }
                val peer = if (via == P2P_VIA) p2pByName[player.gameProfile.name] else null
                val shownVia = when {
                    via == TUNNEL_VIA -> Component.translatable("permalan.status.via.tunnel").string
                    via != P2P_VIA -> via
                    peer?.pathKind == "relay" -> Component.translatable("permalan.status.via.p2p_relay").string
                    else -> Component.translatable("permalan.status.via.p2p_direct", pathLabel(peer?.pathKind)).string
                }
                PlayerInfo(name = player.gameProfile.name, via = shownVia, rttMs = peer?.rttMs)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun classifyVia(remote: java.net.SocketAddress?): String {
        if (remote !is InetSocketAddress) {
            return TUNNEL_VIA
        }
        val addr: InetAddress = remote.address ?: return "Internet"
        if (addr.isLoopbackAddress) {
            // Our own P2P bridge also reaches the server over loopback: tell it apart from other tunnels.
            return if (dev.hopline.p2p.P2pBridgePorts.contains(remote.port)) P2P_VIA else TUNNEL_VIA
        }
        if (addr is Inet4Address && isTailscaleIpv4(addr)) {
            return "Tailscale"
        }
        if (addr.isSiteLocalAddress || addr.isLinkLocalAddress || isIpv6Ula(addr)) {
            return "LAN"
        }
        return "Internet"
    }

    private fun isTailscaleIpv4(addr: Inet4Address): Boolean {
        val b = addr.address
        if (b.size != 4) return false
        val first = b[0].toInt() and 0xFF
        val second = b[1].toInt() and 0xFF
        return first == 100 && (second and 0xC0) == 64
    }

    private fun isIpv6Ula(addr: InetAddress): Boolean {
        if (addr !is Inet6Address) return false
        val b = addr.address
        return b.isNotEmpty() && (b[0].toInt() and 0xFE) == 0xFC
    }

    private data class SnapshotState(
        val session: HostSession?,
        val server: IntegratedServer?,
        val worldName: String?,
        val transports: List<Transport>,
        val provider: String?,
        val p2pHost: P2pHost?,
        val p2pStarting: Boolean,
    )

    private fun mergeP2pTransport(list: List<Transport>, p2p: Transport?): List<Transport> {
        if (p2p == null) return list
        val withoutP2p = list.filterNot { it.type == "p2p" }
        return listOf(p2p) + withoutP2p
    }

    private const val P2P_VIA = "p2p"
    private const val TUNNEL_VIA = "tunnel"

    private fun pathLabel(kind: String?): String = when (kind) {
        "stun" -> "STUN"
        "upnp" -> "UPnP"
        "local6" -> "IPv6"
        "local4" -> "LAN"
        else -> "P2P"
    }

    private fun formatP2pPeers(stats: List<P2pSessionStats>): List<String> =
        stats.filter { it.connected }.map { s ->
            val viaLabel = pathLabel(s.pathKind)
            val rtt = s.rttMs
            if (s.pathKind == "relay") {
                Component.translatable("permalan.p2p.peer_relay", s.peerName, rtt?.toString() ?: "?").string
            } else if (rtt != null) {
                Component.translatable("permalan.p2p.peer", s.peerName, viaLabel, rtt).string
            } else {
                Component.translatable("permalan.p2p.peer_no_rtt", s.peerName, viaLabel).string
            }
        }

    private fun formatModSummary(items: List<String>, limit: Int): String {
        val head = items.take(limit).joinToString(", ")
        val remaining = items.size - limit
        return if (remaining > 0) "$head (+$remaining)" else head
    }

    /**
     * R3: while a server is still running for the lost lease, tell everyone (guests included) that
     * the server is closing, then after a short delay disconnect the local client to a screen
     * explaining what happened. Guests are dropped when the integrated server stops.
     */
    private fun kickToLeaseLostScreen(server: IntegratedServer?, worldName: String?, cloudId: String?) {
        val srv = server ?: return
        if (srv.isRunning) {
            try {
                srv.execute {
                    val playerList = srv.playerListOrNull
                    playerList?.broadcastSystemMessage(
                        Component.translatable("permalan.host.lease_lost_kick"),
                        false,
                    )
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to broadcast lease-lost message: {}", e.message)
            }
        }
        val mc = Minecraft.getInstance()
        Thread({
            try {
                Thread.sleep(LEASE_LOST_KICK_DELAY_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@Thread
            }
            mc.execute {
                if (mc.level == null) return@execute
                val account = cloudId?.let { PermaLanClient.store.bindingForCloud(it) }?.accountId
                if (account == null) {
                    mc.leaveWorld(LeaseLostScreen(worldName, cloudId))
                    return@execute
                }
                // The others play on with somebody else: back to them, now as a guest.
                PermaLan.LOG.info("Joining the player who has the world now")
                mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.title_reconnecting")))
                val session = ActiveJoin.Session(cloudId, account, worldName ?: "", mc.user.name, ActiveJoin.ROLE_GUEST, hostId = mc.user.profileId.toString())
                mc.show(HandoffScreen(session, resume = true))
            }
        }, "PermaLAN-LeaseLost-Kick").apply { isDaemon = true }.start()
    }

    private fun showOverlay(component: Component) {
        val mc = Minecraft.getInstance()
        mc.execute {
            if (mc.player != null) {
                mc.overlayMessage(component, false)
            }
        }
    }

    internal fun showChat(component: Component) {
        val mc = Minecraft.getInstance()
        mc.execute {
            if (mc.player != null) {
                mc.chatMessage(component)
            }
        }
    }

    /** "PermaLAN is free… [Ko-fi]" with a clickable link (B50). */
    private fun kofiLine(): Component {
        val link = Component.translatable("permalan.kofi.link").withStyle { style ->
            style
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(dev.hopline.compat.openUrlClick(KOFI_URL))
                .withHoverEvent(showTextHover(Component.literal(KOFI_URL)))
        }
        return Component.translatable("permalan.kofi.line", link)
    }

    private fun buildInviteComponent(levelId: String, worldName: String): Component? {
        val invite = PermaLanClient.store.inviteFor(levelId, worldName) ?: return null
        val encoded = InviteCodec.encode(invite)
        val copyBtn = Component.translatable("permalan.invite.copy").withStyle { style ->
            style
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(copyClick(encoded))
                .withHoverEvent(
                    showTextHover(Component.translatable("permalan.invite.copy_hover")),
                )
        }
        return Component.translatable("permalan.invite.ready")
            .append(" ")
            .append(copyBtn)
    }

    private fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))
}
