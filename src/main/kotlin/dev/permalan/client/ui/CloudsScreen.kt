// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.permalan.PermaLan
import dev.permalan.client.PermaLanClient
import dev.permalan.client.setup.DropboxSetupScreen
import dev.permalan.client.setup.GoogleSetupScreen
import dev.permalan.client.setup.S3SetupScreen
import dev.permalan.cloud.StripedBackend
import dev.permalan.cloud.VolumeSpec
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.permalan.config.CloudAccount
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.Locale
import java.util.UUID

/**
 * The clouds a world's packs are spread over: the main one plus the volumes that add their free
 * space. The host can add a cloud (an account already connected, or a new one through the usual
 * setup wizards) and remove one, which first moves its packs to the other clouds.
 */
class CloudsScreen(
    private val parent: Screen?,
    private val striped: StripedBackend,
    private val cloudId: String,
    private val levelId: String,
    private val mainAccountId: String?,
    private val editable: Boolean,
) : HoplineScreen(Component.translatable("permalan.clouds.title")) {

    private var usage: List<StripedBackend.CloudUsage>? = null
    private var status: Component? = null
    private var statusColor: Int = HoplineScreen.MUTED
    private var busy = false

    private val rowWidth: Int get() = minOf(ROW_WIDTH, width - 24)

    override fun init() {
        if (usage == null && !busy) refreshUsage()
        pendingMove = pendingMoveText()
        val left = width / 2 - rowWidth / 2
        usage?.forEachIndexed { i, cloud ->
            if (cloud.isMain) return@forEachIndexed
            val remove = Button.builder(Component.translatable("permalan.clouds.remove")) { confirmRemove(cloud) }
                .bounds(left + rowWidth - REMOVE_WIDTH, rowY(i) + 2, REMOVE_WIDTH, HoplineUi.BUTTON_HEIGHT)
                .build()
            remove.active = editable && !busy && !cloud.draining
            addRenderableWidget(remove)
        }
        val buttonWidth = (rowWidth - 2 * GAP) / 3
        val bottomY = height - 28
        val add = Button.builder(Component.translatable("permalan.clouds.add")) {
            Minecraft.getInstance().show(PickCloudScreen("permalan.clouds.add.title") { addAccount(it) })
        }.bounds(left, bottomY, buttonWidth, HoplineUi.BUTTON_HEIGHT).build()
        add.active = editable && !busy
        addRenderableWidget(add)
        val move = Button.builder(Component.translatable("permalan.clouds.move")) {
            Minecraft.getInstance().show(PickCloudScreen("permalan.clouds.move.title") { confirmMove(it) })
        }.bounds(left + buttonWidth + GAP, bottomY, buttonWidth, HoplineUi.BUTTON_HEIGHT).build()
        move.active = editable && !busy
        move.setTooltip(Tooltip.create(Component.translatable("permalan.clouds.move.tooltip")))
        addRenderableWidget(move)
        addRenderableWidget(
            Button.builder(Component.translatable("gui.done")) { onClose() }
                .bounds(left + 2 * (buttonWidth + GAP), bottomY, buttonWidth, HoplineUi.BUTTON_HEIGHT)
                .build()
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val left = centerX - rowWidth / 2
        guiGraphics.drawCenteredString(font, title, centerX, 8, HoplineScreen.TEXT)
        font.split(Component.translatable("permalan.clouds.subtitle"), rowWidth).forEachIndexed { i, line ->
            guiGraphics.drawCenteredString(font, line, centerX, 22 + i * (font.lineHeight + 1), HoplineUi.WARN)
        }
        val clouds = usage
        if (clouds == null) {
            guiGraphics.drawCenteredString(font, Component.translatable("permalan.clouds.loading"), centerX, LIST_TOP + 8, HoplineScreen.MUTED)
        } else {
            clouds.forEachIndexed { i, cloud ->
                val y = rowY(i)
                guiGraphics.fill(left, y, left + rowWidth, y + ROW_HEIGHT - 2, ROW_BG)
                val name = when {
                    cloud.isMain -> Component.translatable("permalan.clouds.main", mainLabel())
                    cloud.draining -> Component.translatable("permalan.clouds.draining", cloud.label)
                    else -> Component.literal(cloud.label)
                }
                guiGraphics.drawString(font, name, left + 6, y + 3, HoplineScreen.TEXT, false)
                guiGraphics.drawString(font, spaceText(cloud), left + 6, y + 3 + font.lineHeight + 1, HoplineUi.CAPTION, false)
            }
            val known = clouds.mapNotNull { it.quota }
            val free = known.sumOf { (it.totalBytes - it.usedBytes).coerceAtLeast(0) }
            val total = known.sumOf { it.totalBytes }
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.clouds.total", gib(free), gib(total)),
                centerX,
                rowY(clouds.size) + 4,
                HoplineScreen.GOOD,
            )
        }
        val shown = status ?: pendingMove
        shown?.let { guiGraphics.drawCenteredString(font, it, centerX, height - 44, if (status != null) statusColor else HoplineScreen.AMBER) }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    // ------------------------------------------------------------------ actions

    private fun refreshUsage() {
        busy = true
        runAsync({ striped.usage() }) { result, error ->
            busy = false
            if (result != null) usage = result
            if (error != null) showError("permalan.clouds.error.load", error)
        }
    }

    private fun addAccount(account: CloudAccount) {
        if (busy) return
        val main = mainAccountId?.let { PermaLanClient.store.account(it) }
        if (main != null && sameCloud(main, account)) {
            setStatus(Component.translatable("permalan.clouds.error.is_main"), HoplineScreen.ERROR)
            return
        }
        busy = true
        setStatus(Component.translatable("permalan.clouds.adding", displayName(account)), HoplineScreen.MUTED)
        val spec = VolumeSpec(
            id = UUID.randomUUID().toString().take(8),
            provider = account.provider,
            appKey = account.appKey,
            refreshToken = account.refreshToken,
            label = displayName(account),
        )
        runAsync({
            striped.addVolume(spec)
            striped.usage()
        }) { result, error ->
            busy = false
            if (result != null) {
                usage = result
                setStatus(Component.translatable("permalan.clouds.added", account.label), HoplineUi.SUCCESS)
            }
            if (error is dev.permalan.cloud.CloudHoldsWorldException) {
                setStatus(Component.translatable("permalan.clouds.error.holds_copy"), HoplineScreen.ERROR)
            } else if (error != null) {
                showError("permalan.clouds.error.add", error)
            }
        }
    }

    /** Schedules moving the world to [account]'s cloud; it happens the next time the world is opened. */
    private fun confirmMove(account: CloudAccount) {
        if (busy) return
        val main = mainAccountId?.let { PermaLanClient.store.account(it) }
        if (main != null && sameCloud(main, account)) {
            setStatus(Component.translatable("permalan.clouds.error.is_main"), HoplineScreen.ERROR)
            return
        }
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    mc.show(this)
                    if (confirmed) {
                        PermaLanClient.store.setPendingMove(cloudId, account.id)
                        pendingMove = pendingMoveText()
                        setStatus(Component.translatable("permalan.clouds.move.scheduled", account.label), HoplineUi.SUCCESS)
                    }
                },
                Component.translatable("permalan.clouds.move.confirm.title", account.label),
                Component.translatable("permalan.clouds.move.confirm.body"),
                Component.translatable("permalan.clouds.move"),
                Component.translatable("gui.cancel"),
            )
        )
    }

    private fun confirmRemove(cloud: StripedBackend.CloudUsage) {
        if (busy) return
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    mc.show(this)
                    if (confirmed) remove(cloud)
                },
                Component.translatable("permalan.clouds.remove_confirm.title", cloud.label),
                Component.translatable("permalan.clouds.remove_confirm.body"),
                Component.translatable("permalan.clouds.remove"),
                Component.translatable("gui.cancel"),
            )
        )
    }

    private fun remove(cloud: StripedBackend.CloudUsage) {
        busy = true
        setStatus(Component.translatable("permalan.clouds.moving", 0, "?"), HoplineScreen.MUTED)
        val mc = Minecraft.getInstance()
        runAsync({
            striped.removeVolume(cloud.id) { done, total ->
                mc.execute { setStatus(Component.translatable("permalan.clouds.moving", done, total), HoplineScreen.MUTED) }
            }
            striped.usage()
        }) { result, error ->
            busy = false
            if (result != null) {
                usage = result
                setStatus(Component.translatable("permalan.clouds.removed", cloud.label), HoplineUi.SUCCESS)
            }
            if (error != null) showError("permalan.clouds.error.remove", error)
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Runs [work] off the render thread and hands the result back on it, then rebuilds the buttons. */
    private fun <T> runAsync(work: () -> T, done: (T?, Exception?) -> Unit) {
        val mc = Minecraft.getInstance()
        rebuildWidgets()
        Thread({
            val outcome = try {
                Result.success(work())
            } catch (e: Exception) {
                Result.failure(e)
            }
            mc.execute {
                done(outcome.getOrNull(), outcome.exceptionOrNull() as Exception?)
                if (mc.currentScreen === this) rebuildWidgets()
            }
        }, "PermaLAN-clouds").apply { isDaemon = true }.start()
    }

    private fun showError(key: String, e: Exception) {
        PermaLan.LOG.warn("Clouds screen: {} failed: {}", key, e.message)
        setStatus(Component.translatable(key, e.message ?: e.javaClass.simpleName), HoplineScreen.ERROR)
    }

    private fun setStatus(message: Component, color: Int) {
        status = message
        statusColor = color
    }

    /** "Moves to X next time" while a move is scheduled; read from disk when the screen opens, not per frame. */
    private var pendingMove: Component? = null

    private fun pendingMoveText(): Component? {
        val store = PermaLanClient.store
        val target = store.pendingMove(cloudId)?.let { store.account(it) } ?: return null
        return Component.translatable("permalan.clouds.move.scheduled", target.label)
    }

    /** The main cloud's account name; the backend only knows it as "main". */
    private fun mainLabel(): String =
        mainAccountId?.let { PermaLanClient.store.account(it) }?.let { displayName(it) }
            ?: Component.translatable("permalan.clouds.main_unknown").string

    /**
     * The account's label, plus the date it was connected when another account has the same label
     * (two Google Drive accounts would otherwise look identical).
     */
    private fun displayName(account: dev.permalan.config.CloudAccount): String {
        val twins = PermaLanClient.store.accounts().count { it.label == account.label }
        if (twins <= 1) return account.label
        val date = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", gameLocale())
            .format(java.time.Instant.ofEpochMilli(account.createdAt).atZone(java.time.ZoneId.systemDefault()))
        return Component.translatable("permalan.clouds.account_added", account.label, date).string
    }

    private fun spaceText(cloud: StripedBackend.CloudUsage): Component {
        val q = cloud.quota ?: return Component.translatable("permalan.clouds.unreachable")
        return Component.translatable(
            "permalan.clouds.space",
            gib(q.usedBytes),
            gib(q.totalBytes),
            gib((q.totalBytes - q.usedBytes).coerceAtLeast(0)),
        )
    }

    private fun rowY(index: Int): Int = LIST_TOP + index * ROW_HEIGHT

    private fun sameCloud(a: CloudAccount, b: CloudAccount): Boolean =
        a.provider == b.provider && a.appKey == b.appKey && a.refreshToken == b.refreshToken

    /**
     * Picks a cloud for [onPick] (add it as space, or move the world there): any connected account
     * that is not the world's main cloud, or a new one through the setup wizard (connected without
     * being bound to any world).
     */
    private inner class PickCloudScreen(
        titleKey: String,
        private val onPick: (CloudAccount) -> Unit,
    ) : HoplineScreen(Component.translatable(titleKey)) {
        override fun init() {
            val store = PermaLanClient.store
            val main = mainAccountId?.let { store.account(it) }
            val candidates = store.ownAccounts().filter { main == null || !sameCloud(it, main) }
            val w = minOf(ROW_WIDTH, width - 24)
            val left = width / 2 - w / 2
            var y = 40
            for (account in candidates.take(MAX_ACCOUNTS)) {
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.clouds.add.use", displayName(account))) {
                        Minecraft.getInstance().show(this@CloudsScreen)
                        onPick(account)
                    }.bounds(left, y, w, HoplineUi.BUTTON_HEIGHT).build()
                )
                y += HoplineUi.BUTTON_HEIGHT + 4
            }
            y += 8
            val third = (w - 2 * GAP) / 3
            val onConnected: (CloudAccount) -> Unit = { account ->
                Minecraft.getInstance().show(this@CloudsScreen)
                onPick(account)
            }
            val store2 = PermaLanClient.store
            addRenderableWidget(
                Button.builder(Component.literal("Dropbox")) {
                    Minecraft.getInstance().show(DropboxSetupScreen(this, levelId, store2, onConnected))
                }.bounds(left, y, third, HoplineUi.BUTTON_HEIGHT).build()
            )
            addRenderableWidget(
                Button.builder(Component.literal("Google Drive")) {
                    Minecraft.getInstance().show(GoogleSetupScreen(this, levelId, store2, onConnected))
                }.bounds(left + third + GAP, y, third, HoplineUi.BUTTON_HEIGHT).build()
            )
            addRenderableWidget(
                Button.builder(Component.literal("S3 / R2")) {
                    Minecraft.getInstance().show(S3SetupScreen(this, levelId, store2, onConnected))
                }.bounds(left + 2 * (third + GAP), y, third, HoplineUi.BUTTON_HEIGHT).build()
            )
            addRenderableWidget(
                Button.builder(Component.translatable("gui.back")) { onClose() }
                    .bounds(width / 2 - 50, height - 28, 100, HoplineUi.BUTTON_HEIGHT)
                    .build()
            )
            newCloudY = y - 12
        }

        private var newCloudY = 0

        override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            super.render(guiGraphics, mouseX, mouseY, partialTick)
            guiGraphics.drawCenteredString(font, title, width / 2, 8, HoplineScreen.TEXT)
            guiGraphics.drawCenteredString(font, Component.translatable("permalan.clouds.add.connected"), width / 2, 26, HoplineUi.CAPTION)
            guiGraphics.drawCenteredString(font, Component.translatable("permalan.clouds.add.new"), width / 2, newCloudY, HoplineUi.CAPTION)
        }

        override fun onClose() {
            Minecraft.getInstance().show(this@CloudsScreen)
        }
    }

    companion object {
        private const val ROW_WIDTH = 320
        private const val ROW_HEIGHT = 26
        private const val REMOVE_WIDTH = 70
        private const val GAP = 8
        private const val LIST_TOP = 48
        private const val MAX_ACCOUNTS = 5
        private const val ROW_BG = 0x40000000

        private fun gib(bytes: Long): String = String.format(Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
