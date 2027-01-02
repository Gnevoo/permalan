// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.compat.openLocalWorld
import dev.hopline.compat.chatMessage
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.hopline.compat.openFileClick
import dev.hopline.compat.mcVersionName
import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.config.PermaLanStore
import dev.permalan.join.HandoffElection
import dev.permalan.join.JoinDecision
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.hopline.mods.ModSync
import dev.permalan.mods.ModCheck
import dev.permalan.mods.ModContent
import dev.permalan.mods.ModListAuthority
import dev.permalan.mods.WorldMods
import dev.permalan.mods.AcceptedMods
import dev.permalan.mods.ModVerdict
import dev.permalan.client.ui.ModMismatchScreen
import dev.permalan.client.ui.RemoveModsConfirmScreen
import dev.permalan.join.WorldBackup
import dev.permalan.join.UnsyncedGuard
import dev.hopline.util.Json
import kotlin.io.path.readText
import net.minecraft.network.chat.ClickEvent
import dev.hopline.p2p.P2pClient
import dev.permalan.sync.UnsupportedWorldFormatException
import net.minecraft.SharedConstants
import dev.permalan.world.WorldVersion
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.chat.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

sealed class HostResult {
    object Started : HostResult()
    data class LostClaim(val holderName: String) : HostResult()
    object Failed : HostResult()
}

object JoinFlow {
    private const val PROGRESS_UPDATE_INTERVAL_MS = 150L
    private const val RATE_MIN_ELAPSED_MS = 2_000L
    private const val CLAIM_HEARTBEAT_INTERVAL_MS = 30_000L
    private const val CLAIM_MAX_MS = 15 * 60 * 1000L
    private const val CLAIM_POLL_MS = 500L
    private const val CLAIM_PHASE_UPDATE_INTERVAL_MS = 4_000L
    private const val CLAIM_PHASE_MIN_PROGRESS_STEP = 5

    private val gson = Json.default
    private data class CachedState(val lastHead: String? = null)

    fun connect(
        mc: Minecraft,
        backend: StorageBackend,
        cloudId: String,
        accountId: String,
        worldName: String,
        hostId: String?,
        decision: JoinDecision.Connect,
        parentScreen: Screen?,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onP2pClient: (P2pClient?) -> Unit = {},
        onBeforeConnect: () -> Unit = {},
        onFailure: (Component) -> Unit,
        /** Called instead of onFailure when the player stopped at the mod check (not a network failure). */
        onModsDeclined: ((Component) -> Unit)? = null,
    ): Boolean {
        if (confirmMods(mc, backend, cloudId, worldName, forHost = false, isCancelled = isCancelled, onFailure = onModsDeclined ?: onFailure) == null) {
            return false
        }
        onStatus(Component.translatable("permalan.join.connecting", decision.holderName))
        val route = dev.hopline.join.TransportConnector.connect(
            transports = dev.permalan.join.JoinPlanner.supported(decision.transports),
            store = dev.permalan.cloud.StorageSignalStore(backend),
            roomId = cloudId,
            peerName = mc.user.name,
            isCancelled = isCancelled,
            onPhase = { phase ->
                if (phase == dev.hopline.join.TransportConnector.Phase.P2P) {
                    onStatus(Component.translatable("permalan.join.p2p", decision.holderName))
                } else {
                    onStatus(Component.translatable("permalan.join.connecting", decision.holderName))
                }
            },
            onP2pClient = onP2pClient,
        )
        if (isCancelled()) {
            route?.p2p?.close()
            return false
        }
        if (route != null) {
            val p2pClient = route.p2p
            if (p2pClient == null) {
                startGuestConnect(
                    mc = mc,
                    parentScreen = parentScreen,
                    addr = dev.hopline.compat.serverAddress(route.host, route.port),
                    worldName = worldName,
                    cloudId = cloudId,
                    accountId = accountId,
                    hostId = hostId,
                    isCancelled = isCancelled,
                    onBeforeConnect = onBeforeConnect,
                )
                return true
            }
            val localPort = route.port
            val addr = dev.hopline.compat.serverAddress("127.0.0.1", localPort)
            val serverLabel = worldName.ifBlank { "PermaLAN" }
            mc.execute {
                if (isCancelled()) {
                    p2pClient.close()
                    return@execute
                }
                setActiveP2p(p2pClient)
                onBeforeConnect()
                PermaLanClient.resetWorldSession()
                ActiveJoin.set(
                    cloudId = cloudId,
                    accountId = accountId,
                    worldName = worldName,
                    selfName = mc.user.name,
                    role = ActiveJoin.ROLE_GUEST,
                    hostId = hostId,
                )
                dev.hopline.compat.connectToServer(
                    parentScreen ?: net.minecraft.client.gui.screens.TitleScreen(),
                    mc,
                    addr,
                    dev.hopline.compat.otherServerData(serverLabel, "127.0.0.1:$localPort"),
                )
            }
            return true
        }
        if (!isCancelled()) {
            onFailure(Component.translatable("permalan.join.unreachable", decision.holderName))
        }
        return false
    }

    fun host(
        mc: Minecraft,
        store: PermaLanStore,
        accountId: String,
        backend: StorageBackend,
        cloudId: String,
        worldName: String,
        head: String?,
        fallbackScreen: Screen?,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onBeforeOpen: () -> Unit = {},
        onFailure: (Component) -> Unit,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): HostResult {
        if (head == null) {
            onFailure(Component.translatable("permalan.join.empty_world"))
            return HostResult.Failed
        }

        val self = SelfHolder.of(mc)
        val leaseManager = LeaseManager(backend, "worlds/$cloudId/lease.json", self)
        val modsHash = PermaLan.modsHash()
        val mcVersion = mcVersionName()
        var claim = leaseManager.claimForStart(modsHash, mcVersion)
        if (claim is AcquireResult.LostRace) {
            claim = leaseManager.claimForStart(modsHash, mcVersion)
        }
        when (claim) {
            is AcquireResult.Acquired -> Unit
            is AcquireResult.HeldBy -> return HostResult.LostClaim(claim.lease.holder?.name ?: "?")
            is AcquireResult.LostRace -> {
                val status = leaseManager.status()
                val holderName = (status as? LeaseStatus.Alive)?.lease?.holder?.name ?: "?"
                return HostResult.LostClaim(holderName)
            }
        }

        // A world moved to another cloud keeps its old copy (and a free lease) behind: hosting it there
        // would fork the world. The mover holds the old lease until moved.json is written, so checking
        // after the claim cannot miss a move.
        if (runCatching { (backend as? dev.permalan.cloud.StripedBackend)?.isMovedAway() == true }.getOrDefault(false)) {
            runCatching { leaseManager.release() }
            onFailure(Component.translatable("permalan.join.world_moved"))
            return HostResult.Failed
        }

        // Keep the claim alive from now on: the mod confirmation below can take the host player minutes.
        val claimStop = AtomicBoolean(false)
        val preparation = HostController.prepareP2pHost(mc, cloudId)
        startClaimKeeper(leaseManager, cloudId, claimStop, preparation)

        // Before opening the world without its mods would delete their blocks. The claim is already held,
        // so waiting guests see that the host has to confirm something on their screen.
        val removeIds = confirmMods(
            mc,
            backend,
            cloudId,
            worldName,
            forHost = true,
            isCancelled = isCancelled,
            onFailure = onFailure,
            onBeforeConfirm = { publishClaimPhase(leaseManager, "confirming", null) },
        )
        if (removeIds == null) {
            claimStop.set(true)
            leaseManager.release()
            return HostResult.Failed
        }

        var result: HostResult = HostResult.Failed
        try {
            result = hostAfterClaim(
                mc = mc,
                store = store,
                accountId = accountId,
                backend = backend,
                cloudId = cloudId,
                worldName = worldName,
                head = head,
                fallbackScreen = fallbackScreen,
                isCancelled = isCancelled,
                onStatus = onStatus,
                onBeforeOpen = onBeforeOpen,
                leaseManager = leaseManager,
                claimStop = claimStop,
                removeIds = removeIds,
                onFailure = onFailure,
                onProgress = onProgress,
            )
        } finally {
            if (result !== HostResult.Started) {
                claimStop.set(true)
            }
        }
        return result
    }

    private fun hostAfterClaim(
        mc: Minecraft,
        store: PermaLanStore,
        accountId: String,
        backend: StorageBackend,
        cloudId: String,
        worldName: String,
        head: String,
        fallbackScreen: Screen?,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onBeforeOpen: () -> Unit,
        leaseManager: LeaseManager,
        claimStop: AtomicBoolean,
        removeIds: Set<String> = emptySet(),
        onFailure: (Component) -> Unit = {},
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): HostResult {
        val savesDir = mc.levelSource.baseDir
        val existingBinding = store.bindingForCloud(cloudId)
        val levelId = existingBinding?.levelId ?: uniqueLevelId(
            savesDir,
            dev.permalan.world.StopPermanence.downloadedLevelId(sanitizeWorldName(worldName), cloudId),
        )
        val targetDir = savesDir.resolve(levelId)
        val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)

        val skipDownload = existingBinding != null &&
            Files.isDirectory(targetDir) &&
            cachedHead(cacheDir) == head
        var unsyncedBackup: Path? = null
        if (skipDownload) {
            if (!versionFits(WorldVersion.of(targetDir.resolve("level.dat")), onFailure)) {
                return HostResult.Failed
            }
        } else {
            if (existingBinding != null && Files.isDirectory(targetDir) &&
                UnsyncedGuard.hasUnsyncedChanges(targetDir, cacheDir.resolve("state.json"))) {
                unsyncedBackup = backupUnsyncedWorld(mc, worldName, targetDir, onStatus, onFailure)
                    ?: return HostResult.Failed
            }
            val downloaded = downloadWorld(
                mc, backend, cloudId, worldName, head, targetDir, cacheDir, leaseManager,
                isCancelled, onStatus, onFailure, onProgress,
            )
            if (!downloaded) return HostResult.Failed
        }
        if (isCancelled()) return HostResult.Failed

        // Removing mods: back the (just updated) world up locally BEFORE Minecraft opens it and drops
        // their blocks. No backup = no removal (the claim is released by the caller on Failed).
        var backupPath: Path? = null
        if (removeIds.isNotEmpty()) {
            backupPath = removeModsWithBackup(mc, backend, cloudId, worldName, targetDir, removeIds, isCancelled, onStatus, onFailure)
                ?: return HostResult.Failed
        }

        if (existingBinding == null || store.account(existingBinding.accountId) == null) {
            store.bindRemote(levelId, accountId, cloudId)
        }

        startHandoffCleanup(backend, cloudId)
        if (isCancelled()) return HostResult.Failed

        openWorldOnClient(
            mc, accountId, cloudId, worldName, levelId, fallbackScreen, isCancelled, onStatus, onBeforeOpen,
            leaseManager, claimStop, removeIds, backupPath,
        )
        unsyncedBackup?.let { backup ->
            announceUnsyncedBackup(mc, backup)
        }
        return HostResult.Started
    }

    /** Backs up a local world with progress never uploaded. Returns the backup, or null when it failed. */
    private fun backupUnsyncedWorld(
        mc: Minecraft,
        worldName: String,
        targetDir: Path,
        onStatus: (Component) -> Unit,
        onFailure: (Component) -> Unit,
    ): Path? {
        onStatus(Component.translatable("permalan.unsynced.backing_up"))
        try {
            val backup = UnsyncedGuard.backupUnsynced(mc.gameDirectory.toPath(), worldName, targetDir)
            PermaLan.LOG.info("Local world had progress never uploaded; backup saved before replacing it")
            return backup
        } catch (e: Exception) {
            PermaLan.LOG.error("Backup of unsynced local world failed; not replacing it", e)
            onFailure(Component.translatable("permalan.unsynced.backup_failed", e.message ?: e.javaClass.simpleName))
            return null
        }
    }

    /** Downloads the world at [head] into [targetDir]. Returns false when hosting must stop. */
    private fun downloadWorld(
        mc: Minecraft,
        backend: StorageBackend,
        cloudId: String,
        worldName: String,
        head: String,
        targetDir: Path,
        cacheDir: Path,
        leaseManager: LeaseManager,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onFailure: (Component) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ): Boolean {
        publishClaimPhase(leaseManager, "downloading", 0)
        GuestWorldUpdates.stop()
        onStatus(Component.translatable("permalan.join.downloading_world", "0.0", "0.0"))
        var lastProgressUpdateMs = 0L
        // Speed and time left, measured from the first progress report (bytes already in the pack cache don't count).
        var rateStartMs = 0L
        var rateStartBytes = -1L
        val phaseReporter = StartPhaseReporter(leaseManager)
        try {
            WorldDownloader(
                backend,
                cloudId,
                cacheDir,
                onLevelDat = { bytes ->
                    if (!versionFits(WorldVersion.of(bytes, cacheDir), onFailure)) throw VersionRefusedException()
                },
                onReplaced = { replaced -> Backups.store(mc).adoptReplaced(replaced, worldName) },
            ).download(head, targetDir) { doneBytes, totalBytes ->
                if (isCancelled()) {
                    throw InterruptedException("Cancelled")
                }
                phaseReporter.onProgress(doneBytes, totalBytes)
                val now = System.currentTimeMillis()
                if (now - lastProgressUpdateMs >= PROGRESS_UPDATE_INTERVAL_MS || (totalBytes > 0L && doneBytes >= totalBytes)) {
                    lastProgressUpdateMs = now
                    onProgress(doneBytes, totalBytes)
                    if (rateStartBytes < 0L) {
                        rateStartBytes = doneBytes
                        rateStartMs = now
                    }
                    val elapsedMs = now - rateStartMs
                    val moved = doneBytes - rateStartBytes
                    val status = if (elapsedMs >= RATE_MIN_ELAPSED_MS && moved > 0L && doneBytes < totalBytes) {
                        val bytesPerSec = moved * 1000.0 / elapsedMs
                        val leftSec = ((totalBytes - doneBytes) / bytesPerSec).toLong().coerceAtLeast(1L)
                        val left = if (leftSec < 90L) "${leftSec} s" else "${(leftSec + 30L) / 60L} min"
                        Component.translatable(
                            "permalan.join.downloading_world_rate",
                            mb(doneBytes), mb(totalBytes), String.format(java.util.Locale.ROOT, "%.1f", bytesPerSec / 1_000_000.0), left,
                        )
                    } else {
                        Component.translatable("permalan.join.downloading_world", mb(doneBytes), mb(totalBytes))
                    }
                    onStatus(status)
                }
            }
        } catch (_: VersionRefusedException) {
            return false
        } catch (e: UnsupportedWorldFormatException) {
            if (isCancelled()) return false
            PermaLan.LOG.info(
                "World manifest formatVersion {} is newer than supported {}; an update is required",
                e.formatVersion,
                dev.permalan.sync.SUPPORTED_FORMAT_VERSION,
            )
            onFailure(Component.translatable("permalan.join.update_required"))
            return false
        } finally {
            phaseReporter.close()
        }
        return true
    }

    /**
     * Backs the world up, then drops [removeIds] from the cloud mod list.
     * Returns the backup path, or null when hosting must stop.
     */
    private fun removeModsWithBackup(
        mc: Minecraft,
        backend: StorageBackend,
        cloudId: String,
        worldName: String,
        targetDir: Path,
        removeIds: Set<String>,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onFailure: (Component) -> Unit,
    ): Path? {
        onStatus(Component.translatable("permalan.mods.remove.backing_up"))
        val dest = WorldBackup.defaultDest(mc.gameDirectory.toPath(), worldName)
        val backupPath = try {
            val bytes = WorldBackup.zip(targetDir, dest)
            PermaLan.LOG.info("World backup before removing mods {}: {} bytes", removeIds, bytes)
            dest
        } catch (e: Exception) {
            PermaLan.LOG.error("World backup failed; mods not removed", e)
            onFailure(Component.translatable("permalan.mods.remove.backup_failed", e.message ?: e.javaClass.simpleName))
            return null
        }
        try {
            ModCheck.removeFromCloud(backend, cloudId, removeIds)
            WorldMods.of(mc.gameDirectory.toPath(), backend, cloudId).remove(removeIds)
        } catch (e: Exception) {
            PermaLan.LOG.error("Could not update mods.json", e)
            onFailure(Component.literal(e.message ?: e.javaClass.simpleName))
            return null
        }
        if (isCancelled()) return null
        return backupPath
    }

    private fun startHandoffCleanup(backend: StorageBackend, cloudId: String) {
        // Housekeeping only: never make the player wait for it.
        Thread({
            try {
                HandoffElection.cleanupExpiredEntries(backend, cloudId)
            } catch (_: Exception) {
            }
        }, "PermaLAN-Handoff-Cleanup").apply { isDaemon = true }.start()
    }

    private fun openWorldOnClient(
        mc: Minecraft,
        accountId: String,
        cloudId: String,
        worldName: String,
        levelId: String,
        fallbackScreen: Screen?,
        isCancelled: () -> Boolean,
        onStatus: (Component) -> Unit,
        onBeforeOpen: () -> Unit,
        leaseManager: LeaseManager,
        claimStop: AtomicBoolean,
        removeIds: Set<String>,
        backupPath: Path?,
    ) {
        publishClaimPhase(leaseManager, "opening", null)
        mc.execute {
            if (isCancelled()) {
                claimStop.set(true)
                leaseManager.release()
                return@execute
            }
            onStatus(Component.translatable("permalan.join.opening"))
            onBeforeOpen()
            ActiveJoin.set(
                cloudId = cloudId,
                accountId = accountId,
                worldName = worldName,
                selfName = mc.user.name,
                role = ActiveJoin.ROLE_HOST,
                hostId = mc.user.profileId.toString(),
            )
            PermaLanClient.requestAutoPublish(levelId)
            mc.openLocalWorld(levelId, fallbackScreen) { mc.show(fallbackScreen) }
            val backup = backupPath
            if (backup != null) {
                val link = Component.literal(backup.toString()).withStyle { st ->
                    st.withUnderlined(true).withClickEvent(openFileClick(backup.parent))
                }
                mc.chatMessage(Component.translatable("permalan.mods.remove.done", removeIds.sorted().joinToString(", ")))
                mc.chatMessage(Component.translatable("permalan.mods.remove.backup_saved", link))
            }
        }
    }

    private fun announceUnsyncedBackup(mc: Minecraft, backup: Path) {
        mc.execute {
            val link = Component.literal(backup.fileName.toString()).withStyle { st ->
                st.withUnderlined(true).withClickEvent(openFileClick(backup.parent))
            }
            mc.chatMessage(Component.translatable("permalan.unsynced.replaced", link))
        }
    }

    /** Keeps the claim until the world is hosted. When it is not, releases it and drops [preparation]. */
    private fun startClaimKeeper(leaseManager: LeaseManager, cloudId: String, stop: AtomicBoolean, preparation: HostPreparation) {
        val thread = Thread({
            var released = false
            fun releaseOnce() {
                if (!released) {
                    released = true
                    preparation.discard()
                    leaseManager.release()
                }
            }
            val deadline = System.currentTimeMillis() + CLAIM_MAX_MS
            try {
                while (true) {
                    if (stop.get()) {
                        releaseOnce()
                        return@Thread
                    }
                    if (HostController.settingsContext().cloudId == cloudId) {
                        return@Thread
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        releaseOnce()
                        return@Thread
                    }
                    val heartbeatAt = System.currentTimeMillis() + CLAIM_HEARTBEAT_INTERVAL_MS
                    while (true) {
                        if (stop.get()) {
                            releaseOnce()
                            return@Thread
                        }
                        if (HostController.settingsContext().cloudId == cloudId) {
                            return@Thread
                        }
                        val now = System.currentTimeMillis()
                        if (now >= deadline) {
                            releaseOnce()
                            return@Thread
                        }
                        if (now >= heartbeatAt) break
                        Thread.sleep(minOf(CLAIM_POLL_MS, heartbeatAt - now))
                    }
                    if (!leaseManager.heartbeat()) {
                        preparation.discard()
                        return@Thread
                    }
                }
            } catch (_: InterruptedException) {
                releaseOnce()
            }
        }, "PermaLAN-Claim").apply { isDaemon = true }
        thread.start()
    }

    /**
     * Compares the local mods with the world's cloud mods.json (see MODS_SPEC.md). Runs on a worker
     * thread and blocks it while the player decides. Returns null to stop, an empty set to go on, or
     * (host only) the mod ids the player confirmed removing from the world.
     */
    private fun confirmMods(
        mc: Minecraft,
        backend: StorageBackend,
        cloudId: String,
        worldName: String,
        forHost: Boolean,
        isCancelled: () -> Boolean,
        onFailure: (Component) -> Unit,
        /** Called on the worker thread right before a confirmation screen is shown to the player. */
        onBeforeConfirm: () -> Unit = {},
    ): Set<String>? {
        val worldMods = WorldMods.of(mc.gameDirectory.toPath(), backend, cloudId)
        val publishedRead = CompletableFuture.supplyAsync { worldMods.read() }
        val mayChange = CompletableFuture.supplyAsync { !forHost || ModListAuthority.mayChangeMods(backend, cloudId) }
        val recorded = runCatching { ModCheck.readCloud(backend, cloudId) }
        val published = publishedRead.join()
        // A guest without the mods is turned away by the game itself; whoever opens the world would lose their blocks.
        if (forHost && published == null && recorded.isFailure) {
            onFailure(Component.translatable("permalan.mods.unreadable"))
            return null
        }
        val cloud = published?.let(ModCheck::fromPublished) ?: recorded.getOrNull()
        // Client-only mods (minimaps, shaders, HUD…), libraries and bundled mods never need to match, either way.
        val hidden = (cloud?.nested ?: emptySet()) + (cloud?.client ?: emptySet()) + PermaLan.neverComparedModIds()
        val local = PermaLan.worldModList()
        fun check(hidden: Set<String>) =
            if (forHost) ModCheck.forHost(cloud?.mods, local, hidden) else ModCheck.forJoin(cloud?.mods, local, hidden)
        // The settings are one more request: read only when something differs.
        if (check(hidden) is ModVerdict.Ok) return emptySet()
        val ignored = ModCheck.ignoredByWorld(backend, cloudId)
        val verdict = check(hidden + ignored).let { found ->
            val added = if (found !is ModVerdict.Warn || mayChange.join()) emptyList() else {
                ModCheck.addedContent(cloud?.mods, local, hidden + ignored, ModContent::touchesWorld)
            }
            if (added.isEmpty()) found else ModCheck.notAllowed(added)
        }
        if (verdict is ModVerdict.Ok) return emptySet()
        val accepted = AcceptedMods(mc.gameDirectory.toPath().resolve("permalan").resolve("accepted-mods.json"))
        if (verdict is ModVerdict.Warn && accepted.covers(cloudId, forHost, verdict.differences)) {
            PermaLan.LOG.info("Mod check: the same {} difference(s) were already accepted", verdict.differences.size)
            return emptySet()
        }
        PermaLan.LOG.info("Mod check ({}): {}", if (forHost) "host" else "join", verdict.javaClass.simpleName)
        onBeforeConfirm()
        val removable = if (forHost && verdict is ModVerdict.Block && mayChange.join()) verdict.missingIds.toSet() else emptySet()
        val wanted = published?.let { ModSync.missing(it.list) }.orEmpty().filter { it.mod.id !in ignored }
        // 0 = cancel, 1 = continue anyway (warnings), 2 = remove the missing mods (host block)
        val choice = CompletableFuture<Int>()
        mc.execute {
            val behind = mc.currentScreen
            val onRemove: (() -> Unit)? = if (removable.isEmpty()) null else {
                {
                    mc.show(
                        RemoveModsConfirmScreen(
                            behind,
                            removable.sorted().joinToString(", "),
                            onConfirmed = { mc.show(behind); choice.complete(2) },
                            onCancel = { mc.show(behind); choice.complete(0) },
                        ),
                    )
                }
            }
            val onInstall: (() -> Unit)? = if (published == null || wanted.isEmpty()) null else {
                {
                    choice.complete(0)
                    mc.show(ModSync.screen(worldName, wanted, worldMods.source(published), onBack = { mc.show(behind) }, onSkip = null))
                }
            }
            mc.show(
                ModMismatchScreen(
                    behind,
                    verdict,
                    onContinue = { mc.show(behind); choice.complete(1) },
                    onCancel = { mc.show(behind); choice.complete(0) },
                    onRemove = onRemove,
                    onInstall = onInstall,
                ),
            )
        }
        if (verdict is ModVerdict.Block && removable.isEmpty()) {
            onFailure(verdict.title)
            return null
        }
        while (true) {
            if (isCancelled()) {
                mc.execute {
                    val sc = mc.currentScreen
                    if (sc is ModMismatchScreen) sc.onClose()
                    if (sc is RemoveModsConfirmScreen) sc.onClose()
                }
                return null
            }
            val r = try {
                choice.get(250, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                null
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            when (r) {
                null -> Unit
                1 -> {
                    if (verdict is ModVerdict.Warn) accepted.add(cloudId, forHost, verdict.differences)
                    return emptySet()
                }
                2 -> return removable
                else -> {
                    onFailure(
                        if (verdict is ModVerdict.Block) verdict.title else Component.translatable("permalan.mods.cancelled"),
                    )
                    return null
                }
            }
        }
    }

    /** The world was saved with another Minecraft version and must not be opened; the player already knows. */
    private class VersionRefusedException : RuntimeException()

    /**
     * A world is only opened with the Minecraft it was saved with: an older one loses what it does not know, and
     * a newer one converts the world for good, which would leave everyone else out.
     */
    private fun versionFits(world: WorldVersion?, onFailure: (Component) -> Unit): Boolean {
        val running = WorldVersion.running()
        if (world == null || world.sameWorldsAs(running)) return true
        PermaLan.LOG.info("World saved with Minecraft {}: not opened with {}", world.name, running.name)
        onFailure(Component.translatable("permalan.join.other_version", world.name, running.name))
        return false
    }

    private fun publishClaimPhase(leaseManager: LeaseManager, phase: String?, progress: Int?) {
        try {
            if (!leaseManager.setStartPhase(phase, progress)) {
                PermaLan.LOG.debug("Start phase {} ({}) not published: claim no longer held", phase, progress)
            }
        } catch (e: Exception) {
            PermaLan.LOG.debug("Could not publish start phase {} ({}): {}", phase, progress, e.javaClass.simpleName)
        }
    }

    /**
     * Publishes the download percentage to the lease from its own daemon thread, at most once every
     * [CLAIM_PHASE_UPDATE_INTERVAL_MS] and only when it moved by at least [CLAIM_PHASE_MIN_PROGRESS_STEP]
     * points, so the download callback never waits on the network. After [close] nothing more is written.
     */
    private class StartPhaseReporter(private val leaseManager: LeaseManager) {
        private val lock = Any()
        private var closed = false
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "PermaLAN-StartPhase").apply { isDaemon = true }
        }
        private var lastSentAt = System.currentTimeMillis()
        private var lastSentPct = 0

        fun onProgress(doneBytes: Long, totalBytes: Long) {
            if (closed || totalBytes <= 0L) return
            val pct = ((doneBytes.coerceIn(0L, totalBytes) * 100) / totalBytes).toInt().coerceIn(0, 100)
            val now = System.currentTimeMillis()
            if (now - lastSentAt < CLAIM_PHASE_UPDATE_INTERVAL_MS) return
            if (pct - lastSentPct < CLAIM_PHASE_MIN_PROGRESS_STEP) return
            lastSentPct = pct
            lastSentAt = now
            executor.execute {
                synchronized(lock) {
                    if (!closed) publishClaimPhase(leaseManager, "downloading", pct)
                }
            }
        }

        /** Stops accepting updates and waits for one in flight to finish, so later phases cannot be overwritten. */
        fun close() {
            synchronized(lock) { closed = true }
            executor.shutdown()
        }
    }

    private fun cachedHead(cacheDir: Path): String? {
        val stateFile = cacheDir.resolve("state.json")
        if (!Files.isRegularFile(stateFile)) return null
        return try {
            gson.fromJson(stateFile.readText(), CachedState::class.java)?.lastHead
        } catch (_: Exception) {
            null
        }
    }

    fun extractHead(status: LeaseStatus): String? = when (status) {
        is LeaseStatus.Absent -> null
        is LeaseStatus.Alive -> status.lease.head
        is LeaseStatus.Expired -> status.lease.head
        is LeaseStatus.Handoff -> status.lease.head
        is LeaseStatus.Idle -> status.lease.head
    }

    fun setActiveP2p(client: P2pClient) = dev.hopline.join.ActiveTunnel.set(client)

    fun closeActiveP2pIfDisconnected() {
        val mc = Minecraft.getInstance()
        if (mc.level != null || mc.player != null) return
        closeActiveP2p()
    }

    fun closeActiveP2p() = dev.hopline.join.ActiveTunnel.close()

    private fun startGuestConnect(
        mc: Minecraft,
        parentScreen: Screen?,
        addr: ServerAddress,
        worldName: String,
        cloudId: String,
        accountId: String,
        hostId: String?,
        isCancelled: () -> Boolean,
        onBeforeConnect: () -> Unit,
    ) {
        val serverLabel = worldName.ifBlank { "PermaLAN" }
        mc.execute {
            if (isCancelled()) {
                return@execute
            }
            onBeforeConnect()
            PermaLanClient.resetWorldSession()
            ActiveJoin.set(
                cloudId = cloudId,
                accountId = accountId,
                worldName = worldName,
                selfName = mc.user.name,
                role = ActiveJoin.ROLE_GUEST,
                hostId = hostId,
            )
            dev.hopline.compat.connectToServer(
                parentScreen ?: net.minecraft.client.gui.screens.TitleScreen(),
                mc,
                addr,
                dev.hopline.compat.otherServerData(serverLabel, "${addr.host}:${addr.port}"),
            )
        }
    }

    private fun sanitizeWorldName(name: String): String {
        val cleaned = name.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return cleaned.ifEmpty { "world" }.take(32)
    }

    private fun uniqueLevelId(savesDir: Path, base: String): String {
        if (!Files.exists(savesDir.resolve(base))) return base
        var n = 2
        while (Files.exists(savesDir.resolve("$base-$n"))) {
            n++
        }
        return "$base-$n"
    }

    private fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))
}
