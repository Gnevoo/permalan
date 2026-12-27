// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.TOAST_PERIODIC
import dev.hopline.compat.mcVersionName
import dev.hopline.compat.show
import dev.hopline.compat.toastSink
import dev.permalan.PermaLan
import dev.permalan.client.Backups
import dev.permalan.client.PermaLanClient
import dev.permalan.client.ServerListBridge
import dev.permalan.client.WorldRemoval
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.config.CloudAccount
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.world.StopPermanence
import dev.permalan.world.WorldDeletion
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.nio.file.Files

/**
 * B49: "Stop being permanent" for one world of this PC. Checks that nobody hosts the world and
 * nobody played it after this PC last saved it (offering to download the newer cloud copy first),
 * warns about what changes, asks the player to type the world name, then unbinds the world (and
 * optionally deletes its cloud copy) off the render thread.
 */
class StopPermanenceScreen(
    parent: Screen,
    private val levelId: String,
    cloudId: String,
    worldName: String,
) : TypedConfirmScreen(Component.translatable("permalan.stop.title", worldName), parent, cloudId, worldName) {

    private sealed class Phase {
        object Checking : Phase()
        data class Blocked(val message: Component, val error: Boolean = false) : Phase()
        object NoLocal : Phase()
        object Freshness : Phase()
        data class Downloading(val doneBytes: Long, val totalBytes: Long) : Phase()
        object Warn : Phase()
        object Working : Phase()
    }

    private var phase: Phase = Phase.Checking

    /** True while the cloud lease check is running; a window resize rebuilds widgets without starting another check. */
    private var checkInFlight: Boolean = false

    @Volatile
    private var downloadCancelled: Boolean = false

    // Set by the CHECKING worker when the cloud check succeeded; used later by DOWNLOADING and WORKING.
    @Volatile
    private var backendRef: StorageBackend? = null

    @Volatile
    private var headRef: String? = null

    @Volatile
    private var accountRef: CloudAccount? = null

    @Volatile
    private var mayDelete: Boolean = false

    // WARN state: kept across rebuildWidgets() (window resize).
    private var deleteCloud: Boolean = false

    override val warning: Boolean get() = phase === Phase.Warn

    override fun shouldCloseOnEsc(): Boolean = phase !== Phase.Working

    override fun init() {
        confirmButton = null
        if (phase === Phase.Checking && !checkInFlight) startCheck()
        when (phase) {
            Phase.Checking -> addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
            is Phase.Blocked -> addCenteredButton(Component.translatable("gui.back"), bottomButtonY) { onClose() }
            Phase.NoLocal -> buildNoLocal()
            Phase.Freshness -> buildFreshness()
            is Phase.Downloading -> addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
            Phase.Warn -> buildWarn()
            Phase.Working -> {}
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)
        val textWidth = minOf(width - 32, MAX_TEXT_WIDTH).coerceAtLeast(60)
        when (val current = phase) {
            Phase.Checking -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(Component.translatable("permalan.stop.checking"), textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            is Phase.Blocked -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(current.message, textWidth),
                centerX,
                BODY_Y,
                if (current.error) HoplineScreen.ERROR else HoplineScreen.TEXT,
            )
            Phase.NoLocal -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(Component.translatable("permalan.stop.no_local"), textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            Phase.Freshness -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(Component.translatable("permalan.stop.fresh.newer"), textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            is Phase.Downloading -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(
                    Component.translatable(
                        "permalan.stop.fresh.downloading",
                        mb(current.doneBytes),
                        mb(current.totalBytes),
                    ),
                    textWidth,
                ),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            Phase.Warn -> renderWarn(guiGraphics)
            Phase.Working -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(Component.translatable("permalan.stop.working"), textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
        }
    }

    override fun onClose() {
        if (phase === Phase.Working) return
        if (phase is Phase.Downloading) downloadCancelled = true
        attempt++
        Minecraft.getInstance().show(parent)
    }

    // ---- Widgets per phase ----

    private fun buildNoLocal() {
        val stack = BUTTON_HEIGHT + GAP
        val download = addCenteredButton(
            Component.translatable("permalan.stop.fresh.download"),
            bottomButtonY - stack,
        ) { startDownload() }
        addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
        setInitialFocus(download)
    }

    private fun buildFreshness() {
        val stack = BUTTON_HEIGHT + GAP
        val download = addCenteredButton(
            Component.translatable("permalan.stop.fresh.download"),
            bottomButtonY - 2 * stack,
        ) { startDownload() }
        addCenteredButton(
            Component.translatable("permalan.stop.fresh.keep_local"),
            bottomButtonY - stack,
        ) {
            warnScroll = 0
            phase = Phase.Warn
            rebuildWidgets()
        }
        addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
        setInitialFocus(download)
    }

    private fun toggleLabel(): Component = Component.literal(
        (if (deleteCloud) "☑ " else "☐ ") + Component.translatable("permalan.stop.delete_cloud").string,
    )

    private fun buildWarn() {
        val folder = "worlds/" + cloudId.take(8) + "…"
        val provider = providerName(accountRef)
        val bullets = listOfNotNull(
            Component.translatable(if (deleteCloud) "permalan.stop.warn.invite" else "permalan.stop.warn.invite_kept"),
            Component.translatable("permalan.stop.warn.local"),
            if (deleteCloud) Component.translatable("permalan.stop.warn.cloud_deleted", provider)
            else if (mayDelete) Component.translatable("permalan.stop.warn.cloud_kept", provider, folder)
            else Component.translatable("permalan.stop.warn.cloud_not_created_here"),
            if (deleteCloud) Component.translatable("permalan.stop.warn.server_list") else null,
            Component.translatable("permalan.stop.warn.new_invite"),
            Component.translatable("permalan.stop.warn.backups"),
        )
        buildWarnPanel(
            bullets = bullets,
            confirmLabel = Component.translatable("permalan.stop.confirm"),
            toggle = if (!mayDelete) null else (::toggleLabel) to {
                deleteCloud = !deleteCloud
                rebuildWidgets() // the list above says what happens to the cloud copy
            },
            onConfirm = ::startStop,
        )
    }

    private fun blockedMessage(a: StopPermanence.Availability): Component = when (a) {
        is StopPermanence.Availability.HostingHere ->
            Component.translatable("permalan.stop.blocked.hosting_here")
        is StopPermanence.Availability.HostedBy ->
            Component.translatable("permalan.stop.blocked.hosted_by", a.name)
        is StopPermanence.Availability.HandoffInProgress ->
            Component.translatable("permalan.stop.blocked.handoff")
        is StopPermanence.Availability.Ok ->
            Component.translatable("permalan.stop.checking")
    }

    // ---- Workers (never touch the cloud on the render thread) ----

    private fun startCheck() {
        val mc = Minecraft.getInstance()
        val inUse = WorldRemoval.isInUse(mc, levelId)
        checkInFlight = true
        val myAttempt = ++attempt
        Thread({
            var next: Phase = Phase.Checking
            try {
                backendRef = null
                headRef = null
                accountRef = null
                val store = PermaLanClient.store
                val binding = store.binding(levelId) ?: error("no binding")
                val account = store.account(binding.accountId) ?: error("no account")
                mayDelete = store.mayDeleteCloud(levelId)
                val backend = Backends.forWorld(account, cloudId)
                val self = Holder(mc.user.profileId.toString(), mc.user.name)
                val status = LeaseManager(backend, "worlds/$cloudId/lease.json", self).status()
                val avail = StopPermanence.availability(status, self.id, inUse)
                val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)
                val localHead = StopPermanence.localHead(cacheDir)
                val localDir = mc.levelSource.baseDir.resolve(levelId)
                val localExists = Files.isDirectory(localDir)
                next = when (avail) {
                    is StopPermanence.Availability.Ok -> {
                        val head = avail.cloudHead
                        backendRef = backend
                        headRef = head
                        accountRef = account
                        when {
                            !localExists && head == null ->
                                Phase.Blocked(
                                    Component.translatable(
                                        "permalan.stop.nothing_left",
                                        Component.translatable(if (mayDelete) "permalan.delete.button" else "permalan.stop.remove_button"),
                                    ),
                                )
                            !localExists -> Phase.NoLocal
                            StopPermanence.freshness(head, localHead) == StopPermanence.Freshness.CLOUD_NEWER ->
                                Phase.Freshness
                            else -> Phase.Warn
                        }
                    }
                    else -> Phase.Blocked(blockedMessage(avail))
                }
            } catch (e: Exception) {
                next = Phase.Blocked(
                    Component.translatable("permalan.stop.blocked.offline", describe(e)),
                    error = true,
                )
            }
            val result = next
            mc.execute {
                if (myAttempt == attempt) {
                    checkInFlight = false
                    phase = result
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-stop").apply { isDaemon = true }.start()
    }

    private fun startDownload() {
        val backend = backendRef
        val head = headRef
        if (backend == null || head == null) return
        val mc = Minecraft.getInstance()
        val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)
        val localDir = mc.levelSource.baseDir.resolve(levelId)
        downloadCancelled = false
        val myAttempt = ++attempt
        phase = Phase.Downloading(0L, 0L)
        rebuildWidgets()
        Thread({
            var next: Phase = Phase.Checking
            try {
                var lastProgressMs = 0L
                WorldDownloader(backend, cloudId, cacheDir) { replaced ->
                    Backups.store(mc).adoptReplaced(replaced, worldName)
                }.download(head, localDir) { done, total ->
                    if (downloadCancelled || myAttempt != attempt) throw InterruptedException("Cancelled")
                    val now = System.currentTimeMillis()
                    if (now - lastProgressMs >= PROGRESS_THROTTLE_MS || (total > 0L && done >= total)) {
                        lastProgressMs = now
                        mc.execute {
                            if (myAttempt == attempt && !downloadCancelled) {
                                phase = Phase.Downloading(done, total)
                            }
                        }
                    }
                }
                next = Phase.Checking
            } catch (e: Exception) {
                if (downloadCancelled || myAttempt != attempt) return@Thread
                next = Phase.Blocked(
                    Component.translatable("permalan.stop.blocked.offline", describe(e)),
                    error = true,
                )
            }
            val result = next
            mc.execute {
                if (myAttempt == attempt && !downloadCancelled) {
                    checkInFlight = false
                    phase = result
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-stop").apply { isDaemon = true }.start()
    }

    private fun startStop() {
        val mc = Minecraft.getInstance()
        val deleteCloudNow = deleteCloud
        val backend = backendRef
        val modsHash = PermaLan.modsHash()
        val myAttempt = ++attempt
        phase = Phase.Working
        rebuildWidgets()
        Thread({
            var failed: Component? = null
            var deletion: WorldDeletion? = null
            if (deleteCloudNow) {
                try {
                    check(PermaLanClient.store.mayDeleteCloud(levelId)) { "this world was not created here" }
                    val d = WorldDeletion(backend ?: error("no backend"), cloudId, Holder(mc.user.profileId.toString(), mc.user.name))
                    when (val free = d.deleteCloudCopy(false, modsHash, mcVersionName())) {
                        is StopPermanence.Availability.Ok -> deletion = d
                        else -> failed = blockedMessage(free)
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not delete the cloud copy of {}: {}", levelId, e.toString())
                    failed = Component.translatable("permalan.stop.cloud_delete_failed", describe(e))
                }
            }
            if (failed == null) {
                try {
                    PermaLanClient.store.unbind(levelId)
                    ServerListBridge.removePermanentEntries(mc, cloudId)
                    deletion?.tidy()
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not stop being permanent: {}", e.toString())
                    failed = Component.translatable("permalan.stop.blocked.offline", describe(e))
                }
            }
            val error = failed
            val cloudDeleted = deletion != null
            mc.execute {
                if (myAttempt != attempt) return@execute
                if (error != null) {
                    phase = Phase.Blocked(error, error = true)
                    rebuildWidgets()
                    return@execute
                }
                PermaLan.LOG.info(
                    "World {} is no longer permanent (cloud copy deleted: {})",
                    levelId,
                    cloudDeleted,
                )
                SystemToast.add(
                    mc.toastSink,
                    TOAST_PERIODIC,
                    Component.translatable("permalan.stop.done_toast_title"),
                    Component.translatable("permalan.stop.done_toast", worldName),
                )
                mc.show(parent)
            }
        }, "PermaLAN-stop").apply { isDaemon = true }.start()
    }

    private companion object {
        private const val PROGRESS_THROTTLE_MS = 250L
    }
}
