// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.wrapLines
import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.TOAST_PERIODIC
import dev.hopline.compat.show
import dev.hopline.compat.toastSink
import dev.permalan.PermaLan
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.client.ServerListBridge
import dev.permalan.client.setup.prettyWorldName
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * B49: the permanent worlds of this PC, opened from PermaLAN's page in Hopline's settings.
 * A world of ours can stop being permanent; a world joined with an invite can only leave the
 * list. Works without being in a world; while hosting, the row buttons are disabled.
 */
class PermanentWorldsScreen(private val parent: Screen?) :
    HoplineScreen(Component.translatable("permalan.worlds.title")) {

    private val store get() = PermaLanClient.store

    private var rows: List<WorldRow> = emptyList()
    private var listTop: Int = LIST_TOP
    private var listBottom: Int = 160

    private val listRowWidth: Int get() = minOf(MAX_ROW_WIDTH, width - 24)

    override fun init() {
        rows = loadRows()
        val centerX = width / 2

        listTop = maxOf(LIST_TOP, TITLE_Y + 12)
        listBottom = (height - 56).coerceAtLeast(listTop + MIN_LIST_HEIGHT)

        val list = WorldList(Minecraft.getInstance(), width, listBottom - listTop, listTop, ROW_HEIGHT)
        addRenderableWidget(list)
        list.replaceEntries(rows.map { WorldEntry(it) })

        val hiddenRows = rows.filter { it.hidden }
        if (hiddenRows.isNotEmpty()) {
            val sharedW = minOf(BUTTON_WIDTH, (width - 28) / 2)
            val totalW = sharedW * 2 + 4
            val leftX = centerX - totalW / 2
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.worlds.show_hidden", hiddenRows.size)) {
                    showHidden(hiddenRows)
                }.bounds(leftX, height - 24, sharedW, BUTTON_HEIGHT).build(),
            )
            addRenderableWidget(
                Button.builder(Component.translatable("gui.done")) {
                    onClose()
                }.bounds(leftX + sharedW + 4, height - 24, sharedW, BUTTON_HEIGHT).build(),
            )
        } else {
            val left = centerX - BUTTON_WIDTH / 2
            addRenderableWidget(
                Button.builder(Component.translatable("gui.done")) {
                    onClose()
                }.bounds(left, height - 24, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
            )
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)
        if (rows.isEmpty()) {
            val emptyY = (listTop + listBottom - font.lineHeight) / 2
            // Wrapped: the hint is a sentence, wider than small windows.
            val lines = font.wrapLines(Component.translatable("permalan.worlds.empty"), (width - 40).coerceAtLeast(80))
            lines.forEachIndexed { i, line ->
                guiGraphics.drawString(font, line, centerX - font.width(line) / 2, emptyY + i * (font.lineHeight + 2), COLOR_MUTED)
            }
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun loadRows(): List<WorldRow> {
        val known = try {
            store.knownRemoteWorlds()
        } catch (t: Exception) {
            PermaLan.LOG.warn("Permanent worlds screen: listing worlds failed: {}", t.javaClass.simpleName)
            emptyList()
        }
        val hiddenIds = try {
            store.hiddenFromServerList()
        } catch (t: Exception) {
            PermaLan.LOG.warn("Permanent worlds screen: reading hidden worlds failed: {}", t.javaClass.simpleName)
            emptySet()
        }
        return known.map { (levelId, cloudId) ->
            val binding = try {
                store.binding(levelId)
            } catch (t: Exception) {
                PermaLan.LOG.warn("Permanent worlds screen: reading a binding failed: {}", t.javaClass.simpleName)
                null
            }
            val account = try {
                binding?.let { store.account(it.accountId) }
            } catch (t: Exception) {
                PermaLan.LOG.warn("Permanent worlds screen: reading an account failed: {}", t.javaClass.simpleName)
                null
            }
            WorldRow(
                levelId = levelId,
                cloudId = cloudId,
                name = prettyWorldName(levelId),
                yours = account?.isOwn == true,
                mayDelete = store.mayDeleteCloud(levelId),
                hidden = cloudId in hiddenIds,
            )
        }
    }

    private fun showHidden(hiddenRows: List<WorldRow>) {
        try {
            for (row in hiddenRows) {
                store.setHiddenFromServerList(row.cloudId, false)
            }
            ServerListBridge.ensurePermanentEntries(Minecraft.getInstance())
        } catch (t: Exception) {
            PermaLan.LOG.warn("Permanent worlds screen: showing hidden worlds failed: {}", t.javaClass.simpleName)
        }
        rebuildWidgets()
    }

    private fun onRowAction(row: WorldRow) {
        if (HostController.isHosting()) return
        val mc = Minecraft.getInstance()
        if (row.yours) {
            mc.show(StopPermanenceScreen(this, row.levelId, row.cloudId, row.name))
        } else {
            askToRemove(row)
        }
    }

    private fun askToRemove(row: WorldRow) {
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    if (confirmed) removeJoinedWorld(row)
                    mc.show(this)
                },
                Component.translatable("permalan.stop.remove_title", row.name),
                Component.translatable("permalan.stop.remove.warn"),
                Component.translatable("permalan.stop.remove.confirm").withStyle(ChatFormatting.RED),
                Component.translatable("gui.cancel"),
            ),
        )
    }

    private fun removeJoinedWorld(row: WorldRow) {
        val mc = Minecraft.getInstance()
        try {
            store.unbind(row.levelId)
        } catch (t: Exception) {
            PermaLan.LOG.warn("Permanent worlds screen: removing the binding failed: {}", t.javaClass.simpleName)
            return
        }
        ServerListBridge.removePermanentEntries(mc, row.cloudId)
        SystemToast.add(
            mc.toastSink,
            TOAST_PERIODIC,
            Component.translatable("permalan.stop.remove.confirm"),
            Component.translatable("permalan.stop.removed_toast", row.name),
        )
    }

    // ---- List and rows ----

    private inner class WorldList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<WorldEntry>(mc, width, height, y, itemHeight) {
        override fun getRowWidth(): Int = listRowWidth
    }

    private inner class WorldEntry(
        private val row: WorldRow,
    ) : ContainerObjectSelectionList.Entry<WorldEntry>() {

        private val actionBtn: Button = run {
            val builder = Button.builder(actionLabel()) {
                onRowAction(row)
            }.bounds(0, 0, ROW_BTN_WIDTH, ITEM_BTN_HEIGHT)
            if (HostController.isHosting()) {
                builder.tooltip(Tooltip.create(Component.translatable("permalan.stop.in_world_hint")))
            }
            builder.build().apply { active = !HostController.isHosting() }
        }

        private val secondBtn: Button? = if (row.yours) {
            val builder = Button.builder(
                if (row.mayDelete) Component.translatable("permalan.delete.button").withStyle(ChatFormatting.RED)
                else Component.translatable("permalan.stop.remove_button"),
            ) {
                when {
                    HostController.isHosting() -> {}
                    row.mayDelete -> Minecraft.getInstance().show(
                        DeleteWorldScreen(this@PermanentWorldsScreen, row.levelId, row.cloudId, row.name),
                    )
                    else -> askToRemove(row)
                }
            }.bounds(0, 0, ROW_BTN_WIDTH, ITEM_BTN_HEIGHT)
            if (HostController.isHosting()) {
                builder.tooltip(Tooltip.create(Component.translatable(if (row.mayDelete) "permalan.delete.in_world_hint" else "permalan.stop.in_world_hint")))
            }
            builder.build().apply { active = !HostController.isHosting() }
        } else {
            null
        }

        private fun actionLabel(): Component =
            Component.translatable(if (row.yours) "permalan.stop.button" else "permalan.stop.remove_button")

        //? if >=1.21.9 {
        /*override fun renderContent(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) {
            drawRow(guiGraphics, contentY, contentX, contentWidth, contentHeight, mouseX, mouseY, hovering, partialTick)
        }
        *///?} else {
        override fun render(
            guiGraphics: GuiGraphics,
            index: Int,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) = drawRow(guiGraphics, top, left, width, height, mouseX, mouseY, hovering, partialTick)
        //?}

        @Suppress("UNUSED_PARAMETER")
        private fun drawRow(
            guiGraphics: GuiGraphics,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) {
            val tag = Component.translatable(
                if (row.yours) "permalan.worlds.yours" else "permalan.worlds.joined",
            ).string
            val separator = "  ·  "
            val tagText = separator + tag + if (row.hidden) {
                separator + Component.translatable("permalan.worlds.hidden").string
            } else {
                ""
            }
            val maxTextWidth = width - ROW_BTN_WIDTH - 12
            val name = font.ellipsize(row.name, (maxTextWidth - font.width(tagText)).coerceAtLeast(0))
            val textY = top + (height - font.lineHeight) / 2
            guiGraphics.drawString(font, name, left + 4, textY, HoplineScreen.TEXT, false)
            guiGraphics.drawString(font, tagText, left + 4 + font.width(name), textY, COLOR_MUTED, false)
            val btnX = left + width - ROW_BTN_WIDTH - 2
            val hosting = HostController.isHosting()
            val second = secondBtn
            if (second != null) {
                val pairY = top + (height - (ITEM_BTN_HEIGHT * 2 + 2)) / 2
                actionBtn.x = btnX
                actionBtn.y = pairY
                actionBtn.active = !hosting
                actionBtn.render(guiGraphics, mouseX, mouseY, partialTick)
                second.x = btnX
                second.y = pairY + ITEM_BTN_HEIGHT + 2
                second.active = !hosting
                second.render(guiGraphics, mouseX, mouseY, partialTick)
            } else {
                actionBtn.x = btnX
                actionBtn.y = top + (height - ITEM_BTN_HEIGHT) / 2
                actionBtn.active = !hosting
                actionBtn.render(guiGraphics, mouseX, mouseY, partialTick)
            }
        }

        override fun children(): List<GuiEventListener> =
            if (secondBtn != null) listOf(actionBtn, secondBtn) else listOf(actionBtn)

        override fun narratables(): List<NarratableEntry> =
            if (secondBtn != null) listOf(actionBtn, secondBtn) else listOf(actionBtn)
    }

    private companion object {
        private const val MAX_ROW_WIDTH = 368
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val ROW_BTN_WIDTH = 150
        private const val ITEM_BTN_HEIGHT = 18
        private const val ROW_HEIGHT = 44
        private const val TITLE_Y = 8
        private const val LIST_TOP = 36
        private const val MIN_LIST_HEIGHT = 40
        private const val COLOR_MUTED = HoplineScreen.MUTED
    }
}

/** One permanent world row: its binding ids, the name shown and whether this PC owns it. */
private data class WorldRow(
    val levelId: String,
    val cloudId: String,
    val name: String,
    val yours: Boolean,
    /** Made permanent on this PC. A player's own world can also be one that they joined, from their other PC. */
    val mayDelete: Boolean,
    val hidden: Boolean,
)
