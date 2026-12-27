// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.TOAST_PERIODIC
import dev.hopline.compat.show
import dev.hopline.compat.toastSink
import dev.permalan.PermaLan
import dev.permalan.access.Ownership
import dev.permalan.client.Backups
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.client.ServerListBridge
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.config.CloudAccount
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.world.StopPermanence
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import java.nio.file.Files
import java.util.Locale

/**
 * B49: "Stop being permanent" for one world of this PC. Checks that nobody hosts the world and
 * nobody played it after this PC last saved it (offering to download the newer cloud copy first),
 * warns about what changes, asks the player to type the world name, then unbinds the world (and
 * optionally deletes its cloud copy) off the render thread.
 */
class StopPermanenceScreen(
    private val parent: Screen,
    private val levelId: String,
    private val cloudId: String,
    private val worldName: String,
) : HoplineScreen(Component.translatable("permalan.stop.title", worldName)) {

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

    // Bumped on the client thread before every worker starts (and on cancel), so stale results are dropped.
    @Volatile
    private var attempt: Int = 0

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

    // WARN state: kept across rebuildWidgets() (window resize).
    private var deleteCloud: Boolean = false
    private var editText: String = ""
    private var confirmButton: Button? = null
    private var warnLines: List<Pair<FormattedCharSequence, Int>> = emptyList()
    private var warnLeft: Int = 0
    private var warnPanelWidth: Int = 0
    private var warnViewTop: Int = 0
    private var warnViewBottom: Int = 0
    private var warnMaxScroll: Int = 0
    private var warnScroll: Int = 0
    private var warnTypeLabelY: Int = 0

    private val bottomButtonY: Int get() = height - 28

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

    //? if >=1.20.2 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (phase === Phase.Warn && warnMaxScroll > 0) {
            val next = (warnScroll - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, warnMaxScroll)
            if (next != warnScroll) {
                warnScroll = next
                return true
            }
            if (scrollY != 0.0) return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (phase === Phase.Warn && warnMaxScroll > 0) {
            val next = (warnScroll - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, warnMaxScroll)
            if (next != warnScroll) {
                warnScroll = next
                return true
            }
            if (scrollY != 0.0) return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollY)
    }
    *///?}

    override fun onClose() {
        if (phase === Phase.Working) return
        if (phase is Phase.Downloading) downloadCancelled = true
        attempt++
        Minecraft.getInstance().show(parent)
    }

    // ---- Widgets per phase ----

    private fun fittedWidth(label: Component): Int =
        minOf(width - 24, maxOf(BUTTON_WIDTH, font.width(label.string) + 20))

    private fun addCenteredButton(label: Component, y: Int, action: () -> Unit): Button {
        val w = fittedWidth(label)
        val button = Button.builder(label) { action() }
            .bounds(width / 2 - w / 2, y, w, BUTTON_HEIGHT).build()
        addRenderableWidget(button)
        return button
    }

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

    private fun mayDeleteCloud(): Boolean = 
        StopPermanence.mayDeleteCloud(accountRef, levelId, cloudId) && Ownership.mayDeleteCloud(cloudId)

    private fun toggleLabel(): Component = Component.literal(
        (if (deleteCloud) "☑ " else "☐ ") + Component.translatable("permalan.stop.delete_cloud").string,
    )

    private fun canConfirm(): Boolean = editText.trim().equals(worldName.trim(), ignoreCase = true)

    private fun updateConfirm() {
        confirmButton?.active = canConfirm()
    }

    private fun buildWarn() {
        val centerX = width / 2
        val buttonY = bottomButtonY
        val editW = minOf(EDIT_BOX_WIDTH, width - 24)
        val editY = buttonY - EDIT_GAP - EDIT_BOX_HEIGHT
        val typeLabelY = editY - font.lineHeight - 2
        val toggleW = fittedWidth(toggleLabel())
        val mayDelete = mayDeleteCloud()
        val toggleY = if (mayDelete) typeLabelY - 6 - BUTTON_HEIGHT else typeLabelY

        // The bullets live above the controls; they scroll when the window is too short for all of them.
        val viewTop = BODY_Y
        val viewBottom = toggleY - 6
        // Whole lines only, so no bullet is shown cut in half when the list scrolls.
        val viewH = ((viewBottom - viewTop) / LINE_STEP * LINE_STEP).coerceAtLeast(LINE_STEP)
        warnTypeLabelY = typeLabelY
        warnViewTop = viewTop
        warnViewBottom = viewTop + viewH

        val panelW = minOf(width - 32, MAX_WARN_WIDTH).coerceAtLeast(60)
        warnPanelWidth = panelW
        warnLeft = (width - panelW) / 2
        val lines = ArrayList<Pair<FormattedCharSequence, Int>>()
        for (line in font.wrapLines(Component.translatable("permalan.stop.warn.header"), panelW)) {
            lines.add(line to 0)
        }
        val folder = "worlds/" + cloudId.take(8) + "…"
        val provider = providerName(accountRef)
        val bullets = listOf(
            Component.translatable("permalan.stop.warn.invite"),
            Component.translatable("permalan.stop.warn.local"),
            if (mayDelete) Component.translatable("permalan.stop.warn.cloud_kept", provider, folder)
            else Component.translatable("permalan.stop.warn.cloud_not_created_here"),
            Component.translatable("permalan.stop.warn.server_list"),
            Component.translatable("permalan.stop.warn.new_invite"),
            Component.translatable("permalan.stop.warn.backups"),
        )
        for (bullet in bullets) {
            val wrapped = font.wrapLines(
                Component.literal("• ").append(bullet),
                (panelW - BULLET_INDENT).coerceAtLeast(20),
            )
            wrapped.forEachIndexed { index, line ->
                lines.add(line to if (index == 0) 0 else BULLET_INDENT)
            }
        }
        warnLines = lines
        warnMaxScroll = maxOf(0, lines.size * LINE_STEP - viewH)
        warnScroll = warnScroll.coerceIn(0, warnMaxScroll)

        if (mayDelete) {
            val toggle = Button.builder(toggleLabel()) { pressed ->
                deleteCloud = !deleteCloud
                pressed.message = toggleLabel()
            }.bounds(centerX - toggleW / 2, toggleY, toggleW, BUTTON_HEIGHT).build()
            addRenderableWidget(toggle)
        }

        val edit = EditBox(
            font,
            centerX - editW / 2,
            editY,
            editW,
            EDIT_BOX_HEIGHT,
            Component.translatable("permalan.stop.type_name"),
        )
        edit.setMaxLength(maxOf(48, worldName.length + 16))
        edit.value = editText
        edit.setResponder { text ->
            editText = text
            updateConfirm()
        }
        addRenderableWidget(edit)

        val halfW = minOf(BUTTON_WIDTH, (width - 24 - GAP) / 2)
        val totalW = 2 * halfW + GAP
        val leftX = centerX - totalW / 2
        val cancel = Button.builder(Component.translatable("gui.cancel")) {
            onClose()
        }.bounds(leftX, buttonY, halfW, BUTTON_HEIGHT).build()
        val confirm = Button.builder(
            Component.translatable("permalan.stop.confirm").withStyle(ChatFormatting.RED),
        ) {
            startStop()
        }.bounds(leftX + halfW + GAP, buttonY, halfW, BUTTON_HEIGHT).build()
        confirm.active = canConfirm()
        confirmButton = confirm
        addRenderableWidget(cancel)
        addRenderableWidget(confirm)
        setInitialFocus(cancel)
    }

    // ---- Drawing helpers ----

    private fun drawCenteredLines(
        guiGraphics: GuiGraphics,
        lines: List<FormattedCharSequence>,
        centerX: Int,
        top: Int,
        color: Int,
    ) {
        lines.forEachIndexed { index, line ->
            guiGraphics.drawString(font, line, centerX - font.width(line) / 2, top + index * LINE_STEP, color)
        }
    }

    private fun renderWarn(guiGraphics: GuiGraphics) {
        val viewH = (warnViewBottom - warnViewTop).coerceAtLeast(LINE_STEP)
        if (warnLines.isNotEmpty()) {
            guiGraphics.enableScissor(warnLeft, warnViewTop, warnLeft + warnPanelWidth, warnViewBottom)
            var y = warnViewTop - warnScroll
            for ((line, offset) in warnLines) {
                if (y + font.lineHeight > warnViewTop && y < warnViewBottom) {
                    guiGraphics.drawString(font, line, warnLeft + offset, y, HoplineScreen.TEXT)
                }
                y += LINE_STEP
            }
            guiGraphics.disableScissor()
        }
        if (warnMaxScroll > 0) {
            val trackX = minOf(warnLeft + warnPanelWidth + 4, width - 6)
            guiGraphics.fill(trackX, warnViewTop, trackX + 4, warnViewBottom, 0x60000000)
            val thumbH = maxOf(12, viewH * viewH / (viewH + warnMaxScroll)).coerceAtMost(viewH)
            val thumbY = warnViewTop + (viewH - thumbH) * warnScroll / warnMaxScroll
            guiGraphics.fill(trackX, thumbY, trackX + 4, thumbY + thumbH, 0xFFC0C0C0.toInt())
        }
        guiGraphics.drawCenteredString(
            font,
            Component.translatable("permalan.stop.type_name"),
            width / 2,
            warnTypeLabelY,
            COLOR_MUTED,
        )
    }

    private fun providerName(account: CloudAccount?): String = when (account?.provider) {
        "gdrive", "gscript" -> "Google Drive"
        "dropbox" -> "Dropbox"
        "s3" -> "S3"
        else -> account?.label ?: ""
    }

    private fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / 1_000_000.0)

    private fun describe(e: Exception): String = e.javaClass.simpleName + (e.message?.take(80) ?: "")

    // ---- Workers (never touch the cloud on the render thread) ----

    private fun startCheck() {
        val mc = Minecraft.getInstance()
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
                val backend = Backends.forWorld(account, cloudId)
                val self = Holder(mc.user.profileId.toString(), mc.user.name)
                val status = LeaseManager(backend, "worlds/$cloudId/lease.json", self).status()
                val avail = StopPermanence.availability(status, self.id, HostController.isHosting())
                val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)
                val localHead = StopPermanence.localHead(cacheDir)
                val localDir = mc.levelSource.baseDir.resolve(levelId)
                val localExists = Files.isDirectory(localDir)
                next = when (avail) {
                    is StopPermanence.Availability.HostingHere ->
                        Phase.Blocked(Component.translatable("permalan.stop.blocked.hosting_here"))
                    is StopPermanence.Availability.HostedBy ->
                        Phase.Blocked(Component.translatable("permalan.stop.blocked.hosted_by", avail.name))
                    is StopPermanence.Availability.HandoffInProgress ->
                        Phase.Blocked(Component.translatable("permalan.stop.blocked.handoff"))
                    is StopPermanence.Availability.Ok -> {
                        val head = avail.cloudHead
                        backendRef = backend
                        headRef = head
                        accountRef = account
                        when {
                            !localExists && head == null ->
                                Phase.Blocked(Component.translatable("permalan.stop.no_local"))
                            !localExists -> Phase.NoLocal
                            StopPermanence.freshness(head, localHead) == StopPermanence.Freshness.CLOUD_NEWER ->
                                Phase.Freshness
                            else -> Phase.Warn
                        }
                    }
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
                dev.permalan.client.GuestWorldUpdates.stop()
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
        val deleteCloudNow = deleteCloud && mayDeleteCloud()
        val backend = backendRef
        val myAttempt = ++attempt
        phase = Phase.Working
        rebuildWidgets()
        Thread({
            var cloudError: String? = null
            var failure: Component? = null
            var failureDetail: String? = null
            try {
                // Before anything is given up: if the players cannot be saved, the world stays as it was.
                backend?.let {
                    dev.permalan.world.HoplineWorldFiles.toWorld(
                        dev.permalan.cloud.CloudPlayerDataStore(it, cloudId), cloudId, mc.levelSource.baseDir.resolve(levelId),
                    )
                }
                val store = PermaLanClient.store
                store.unbind(levelId)
                ServerListBridge.removePermanentEntries(mc, cloudId)
            } catch (e: Exception) {
                failureDetail = describe(e)
                failure = Component.translatable("permalan.stop.blocked.offline", failureDetail)
            }
            if (failure == null && deleteCloudNow) {
                try {
                    val b = backend ?: error("no backend")
                    StopPermanence.deleteCloudCopy(b, cloudId)
                } catch (e: Exception) {
                    cloudError = e.javaClass.simpleName
                }
            }
            val failed = failure
            val detail = failureDetail
            val failedCloud = cloudError
            val cloudDeleted = deleteCloudNow && failedCloud == null
            mc.execute {
                if (myAttempt != attempt) return@execute
                if (failed != null) {
                    PermaLan.LOG.warn("Could not stop being permanent: {}", detail)
                    phase = Phase.Blocked(failed, error = true)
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
                if (failedCloud != null) {
                    SystemToast.add(
                        mc.toastSink,
                        TOAST_PERIODIC,
                        Component.translatable("permalan.stop.done_toast_title"),
                        Component.translatable("permalan.stop.cloud_delete_failed", failedCloud),
                    )
                }
                mc.show(parent)
            }
        }, "PermaLAN-stop").apply { isDaemon = true }.start()
    }

    private companion object {
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val GAP = 4
        private const val TITLE_Y = 16
        private const val BODY_Y = 40
        private const val LINE_STEP = 10
        private const val BULLET_INDENT = 10
        private const val MAX_TEXT_WIDTH = 420
        private const val MAX_WARN_WIDTH = 420
        private const val EDIT_BOX_WIDTH = 200
        private const val EDIT_BOX_HEIGHT = 20
        private const val EDIT_GAP = 6
        private const val PROGRESS_THROTTLE_MS = 250L
        private const val SCROLL_STEP = 24.0
        private const val COLOR_MUTED = HoplineScreen.MUTED
    }
}
