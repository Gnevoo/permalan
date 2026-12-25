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
import dev.permalan.client.WorldRemoval
import dev.permalan.cloud.Backends
import dev.permalan.config.CloudAccount
import dev.permalan.lease.Holder
import dev.permalan.world.StopPermanence
import dev.permalan.world.WorldDeletion
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.nio.file.Files
import java.nio.file.Path

/**
 * "Delete world": the copy in the cloud goes for good, the one on this computer becomes a backup,
 * and the world leaves the list.
 */
class DeleteWorldScreen(
    parent: Screen,
    private val levelId: String,
    cloudId: String,
    worldName: String,
) : TypedConfirmScreen(Component.translatable("permalan.delete.title", worldName), parent, cloudId, worldName) {

    private sealed class Phase {
        object Checking : Phase()
        data class Blocked(val message: Component) : Phase()
        data class Unreachable(val error: String) : Phase()
        object NothingLeft : Phase()
        object Warn : Phase()
        data class Working(val message: Component) : Phase()
        data class Failed(val message: Component, val hint: Component) : Phase()
    }

    private var phase: Phase = Phase.Checking
    private var checkInFlight: Boolean = false

    @Volatile private var deletion: WorldDeletion? = null
    @Volatile private var accountRef: CloudAccount? = null
    @Volatile private var hasCloud = false
    @Volatile private var hasLocal = false
    @Volatile private var older = false

    /** Friends may have had it. */
    @Volatile private var uploaded = false
    @Volatile private var backupDays = 0

    /** The cloud cannot be asked, and the player wants the world off this computer anyway. */
    private var pcOnly = false

    override val warning: Boolean get() = phase === Phase.Warn

    override fun shouldCloseOnEsc(): Boolean = phase !is Phase.Working

    override fun init() {
        confirmButton = null
        if (phase === Phase.Checking && !checkInFlight) startCheck()
        when (phase) {
            Phase.Checking -> addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
            is Phase.Blocked -> addCenteredButton(Component.translatable("gui.back"), bottomButtonY) { onClose() }
            is Phase.Unreachable -> buildUnreachable()
            Phase.NothingLeft -> buildNothingLeft()
            Phase.Warn -> buildWarn()
            is Phase.Working -> {}
            is Phase.Failed -> buildFailed()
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
                HoplineScreen.TEXT,
            )
            is Phase.Unreachable -> drawWithHint(
                guiGraphics,
                Component.translatable("permalan.delete.unreachable", current.error),
                Component.translatable("permalan.delete.unreachable.hint"),
                centerX,
                textWidth,
            )
            Phase.NothingLeft -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(Component.translatable("permalan.delete.nothing_left"), textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            Phase.Warn -> renderWarn(guiGraphics)
            is Phase.Working -> drawCenteredLines(
                guiGraphics,
                font.wrapLines(current.message, textWidth),
                centerX,
                BODY_Y,
                HoplineScreen.TEXT,
            )
            is Phase.Failed -> drawWithHint(
                guiGraphics,
                current.message,
                current.hint,
                centerX,
                textWidth,
            )
        }
    }

    override fun onClose() {
        if (phase is Phase.Working) return
        attempt++
        Minecraft.getInstance().show(parent)
    }

    // ---- Widgets per phase ----

    private fun buildUnreachable() {
        val stack = BUTTON_HEIGHT + GAP
        val retry = addCenteredButton(Component.translatable("permalan.delete.retry"), bottomButtonY - 2 * stack) {
            pcOnly = false
            phase = Phase.Checking
            rebuildWidgets()
        }
        addCenteredButton(Component.translatable("permalan.delete.pc_only"), bottomButtonY - stack) {
            pcOnly = true
            warnScroll = 0
            phase = Phase.Warn
            rebuildWidgets()
        }
        addCenteredButton(Component.translatable("gui.back"), bottomButtonY) { onClose() }
        setInitialFocus(retry)
    }

    private fun buildNothingLeft() {
        val stack = BUTTON_HEIGHT + GAP
        addCenteredButton(Component.translatable("permalan.stop.remove.confirm"), bottomButtonY - stack) {
            startDelete()
        }
        val cancel = addCenteredButton(Component.translatable("gui.cancel"), bottomButtonY) { onClose() }
        setInitialFocus(cancel)
    }

    private fun buildFailed() {
        val stack = BUTTON_HEIGHT + GAP
        addCenteredButton(Component.translatable("permalan.delete.retry"), bottomButtonY - stack) {
            startDelete()
        }
        addCenteredButton(Component.translatable("gui.back"), bottomButtonY) { onClose() }
    }

    private fun buildWarn() {
        val bullets = ArrayList<Component>()
        // Before 1.3 nobody noted whose cloud it was. The world its creator made does not have a name of ours.
        if (!pcOnly && hasCloud && levelId.startsWith("PermaLAN-")) bullets.add(Component.translatable("permalan.delete.warn.whose"))
        when {
            pcOnly -> bullets.add(
                Component.translatable(
                    "permalan.stop.warn.cloud_kept",
                    providerName(accountRef),
                    "worlds/" + cloudId.take(8) + "…",
                ),
            )
            hasCloud -> bullets.add(Component.translatable("permalan.delete.warn.cloud", providerName(accountRef)))
            else -> bullets.add(Component.translatable("permalan.delete.warn.no_cloud"))
        }
        if (hasLocal) {
            bullets.add(
                if (backupDays > 0) Component.translatable("permalan.delete.warn.backup_days", backupDays)
                else Component.translatable("permalan.delete.warn.backup"),
            )
        } else if (!pcOnly) {
            bullets.add(Component.translatable("permalan.delete.warn.no_local"))
        }
        if (older && !pcOnly) bullets.add(Component.translatable("permalan.delete.warn.older"))
        if (!pcOnly && hasCloud) bullets.add(Component.translatable("permalan.stop.warn.server_list"))

        val confirmLabel = Component.translatable(
            if (pcOnly) "permalan.delete.confirm_pc_only" else "permalan.delete.confirm",
        )
        buildWarnPanel(
            bullets = bullets,
            confirmLabel = confirmLabel,
            toggle = null,
            onConfirm = ::startDelete,
        )
    }

    private fun drawWithHint(
        guiGraphics: GuiGraphics,
        message: Component,
        hint: Component,
        centerX: Int,
        textWidth: Int,
    ) {
        val msgLines = font.wrapLines(message, textWidth)
        drawCenteredLines(guiGraphics, msgLines, centerX, BODY_Y, HoplineScreen.ERROR)
        val hintTop = BODY_Y + (msgLines.size + 1) * LINE_STEP
        drawCenteredLines(guiGraphics, font.wrapLines(hint, textWidth), centerX, hintTop, COLOR_MUTED)
    }

    private fun blocked(a: StopPermanence.Availability): Phase.Blocked = Phase.Blocked(
        when (a) {
            is StopPermanence.Availability.HostingHere ->
                Component.translatable("permalan.delete.blocked.hosting_here")
            is StopPermanence.Availability.HostedBy ->
                Component.translatable("permalan.stop.blocked.hosted_by", a.name)
            is StopPermanence.Availability.HandoffInProgress ->
                Component.translatable("permalan.stop.blocked.handoff")
            is StopPermanence.Availability.Ok ->
                Component.translatable("permalan.stop.checking")
        },
    )

    // ---- Workers (never touch the cloud on the render thread) ----

    private fun startCheck() {
        val mc = Minecraft.getInstance()
        val inUse = WorldRemoval.isInUse(mc, levelId)
        checkInFlight = true
        val myAttempt = ++attempt
        Thread({
            val result: Phase = try {
                hasLocal = Files.isDirectory(WorldDeletion.worldFolder(mc.levelSource.baseDir, levelId))
                backupDays = Backups.store(mc).retentionDays
                val store = PermaLanClient.store
                val account = store.binding(levelId)?.let { store.account(it.accountId) } ?: error("no account")
                accountRef = account
                check(account.isOwn) { "the cloud of somebody else" }
                if (inUse) blocked(StopPermanence.Availability.HostingHere) else {
                    val d = deletion ?: WorldDeletion(
                        Backends.forWorld(account, cloudId),
                        cloudId,
                        Holder(mc.user.profileId.toString(), mc.user.name),
                    ).also { deletion = it }
                    when (val free = d.availability(false)) {
                        is StopPermanence.Availability.Ok -> {
                            hasCloud = d.hasCloudCopy()
                            val cache = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(cloudId)
                            val localHead = StopPermanence.localHead(cache)
                            uploaded = localHead != null
                            older = hasLocal && StopPermanence.freshness(free.cloudHead, localHead) == StopPermanence.Freshness.CLOUD_NEWER
                            if (hasCloud || hasLocal) Phase.Warn else Phase.NothingLeft
                        }
                        else -> blocked(free)
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Cannot tell whether {} can be deleted: {}", levelId, e.toString())
                Phase.Unreachable(describe(e))
            }
            mc.execute {
                if (myAttempt == attempt) {
                    checkInFlight = false
                    phase = result
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-delete").apply { isDaemon = true }.start()
    }

    private fun show(myAttempt: Int, message: Component) {
        Minecraft.getInstance().execute {
            if (myAttempt == attempt && phase is Phase.Working) {
                phase = Phase.Working(message)
            }
        }
    }

    private fun startDelete() {
        val mc = Minecraft.getInstance()
        if (WorldRemoval.isInUse(mc, levelId)) {
            phase = blocked(StopPermanence.Availability.HostingHere)
            rebuildWidgets()
            return
        }
        val myAttempt = ++attempt
        val pcOnlyNow = pcOnly
        // Even with nothing left there: without the mark a friend's old copy could take its place.
        val cloudToo = !pcOnlyNow && (hasCloud || uploaded)
        val modsHash = PermaLan.modsHash()
        val nothingLeft = !hasCloud && !hasLocal
        phase = Phase.Working(
            Component.translatable(if (cloudToo) "permalan.delete.working" else "permalan.delete.working_pc"),
        )
        rebuildWidgets()
        Thread({
            var failed: Phase? = null
            var backup: Path? = null
            if (cloudToo) {
                try {
                    val free = deletion!!.deleteCloudCopy(false, modsHash, mcVersionName()) { done, all ->
                        show(myAttempt, Component.translatable("permalan.delete.working_files", done, all))
                    }
                    if (free is StopPermanence.Availability.Ok) hasCloud = false else failed = blocked(free)
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not delete the cloud copy of {}: {}", levelId, e.toString())
                    failed = Phase.Failed(
                        Component.translatable("permalan.delete.failed.cloud", describe(e)),
                        Component.translatable("permalan.delete.failed.cloud.hint"),
                    )
                }
            }
            if (failed == null) {
                try {
                    show(myAttempt, Component.translatable("permalan.delete.working_pc"))
                    backup = WorldRemoval.takeOff(mc, levelId, cloudId, worldName)
                    if (!pcOnlyNow) deletion?.tidy()
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not take {} off this computer: {}", levelId, e.toString())
                    failed = Phase.Failed(
                        Component.translatable("permalan.delete.failed.pc", describe(e)),
                        Component.translatable("permalan.delete.failed.pc.hint"),
                    )
                }
            }
            val result = failed
            val savedBackup = backup
            mc.execute {
                if (myAttempt != attempt) return@execute
                if (result != null) {
                    phase = result
                    rebuildWidgets()
                    return@execute
                }
                PermaLan.LOG.info(
                    "World {} deleted (cloud deleted: {}, backup: {})",
                    levelId,
                    cloudToo,
                    savedBackup != null,
                )
                val (toastTitle, toastText) = if (pcOnlyNow || nothingLeft) {
                    Component.translatable("permalan.stop.remove.confirm") to
                        Component.translatable("permalan.stop.removed_toast", worldName)
                } else {
                    Component.translatable("permalan.delete.done_title") to
                        Component.translatable(
                            if (savedBackup != null) "permalan.delete.done_backup" else "permalan.delete.done",
                            worldName,
                        )
                }
                SystemToast.add(mc.toastSink, TOAST_PERIODIC, toastTitle, toastText)
                mc.show(parent)
            }
        }, "PermaLAN-delete").apply { isDaemon = true }.start()
    }
}
