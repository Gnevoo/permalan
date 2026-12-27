// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.currentScreen
import dev.hopline.compat.scrollY
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.mods.IgnorableMod
import dev.permalan.mods.IgnorableMods
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * The world's mods, each one compared or ignored when somebody joins or opens the world. The ones that leave
 * something in the world carry a mark, and ignoring them asks first: opening the world without them deletes it.
 */
class IgnoredModsScreen(
    private val parent: Screen?,
    private val backend: StorageBackend?,
    private val cloudId: String?,
    initial: List<String>,
    private val editable: Boolean,
    private val onDone: (List<String>) -> Unit,
) : HoplineScreen(Component.translatable("permalan.settings.ignored_mods.title")) {

    private val ignored = LinkedHashSet(initial)
    private var mods: List<IgnorableMod>? = null
    private var loadStarted = false
    private var query = ""
    private var list: ModList? = null
    private var listTop = 0
    private var listBottom = 0

    override fun init() {
        if (!loadStarted) {
            loadStarted = true
            startLoad()
        }
        val column = COLUMN_WIDTH.coerceAtMost(width - 30)
        val left = (width - column) / 2
        val hintLines = font.wrapLines(HINT, column).size
        val searchY = HINT_Y + hintLines * LINE_HEIGHT + 4
        val box = EditBox(font, left, searchY, column, BUTTON_HEIGHT, SEARCH)
        box.setHint(SEARCH)
        box.setMaxLength(64)
        box.value = query
        box.setResponder { text ->
            query = text
            refresh(keepScroll = false)
        }
        addRenderableWidget(box)

        listTop = searchY + BUTTON_HEIGHT + 4
        listBottom = (height - 32).coerceAtLeast(listTop + ITEM_HEIGHT)
        val rows = ModList(column)
        list = rows
        addRenderableWidget(rows)
        refresh(keepScroll = false)

        val buttonY = height - 26
        if (editable) {
            val half = (column - GAP) / 2
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.list.done")) {
                    onDone(ignored.toList())
                    Minecraft.getInstance().show(parent)
                }.bounds(left, buttonY, half, BUTTON_HEIGHT).build(),
            )
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.cancel")) { onClose() }
                    .bounds(left + half + GAP, buttonY, half, BUTTON_HEIGHT).build(),
            )
        } else {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.list.done")) { onClose() }
                    .bounds(width / 2 - 75, buttonY, 150, BUTTON_HEIGHT).build(),
            )
        }
    }

    /** The world's list comes from the cloud and looking into every jar takes a moment: off the render thread. */
    private fun startLoad() {
        val installed = PermaLan.worldModList()
        val before = ignored.toSet()
        Thread({
            val found = try {
                IgnorableMods.collect(backend, cloudId, installed, before)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not list the world's mods: {}", e.toString())
                emptyList()
            }
            Minecraft.getInstance().execute {
                mods = found
                refresh(keepScroll = false)
            }
        }, "PermaLAN-IgnoredMods").apply { isDaemon = true }.start()
    }

    private fun refresh(keepScroll: Boolean) {
        val rows = list ?: return
        val scroll = if (keepScroll) rows.scrollY else 0.0
        rows.replaceEntries(
            mods.orEmpty()
                .filter { it.name.contains(query.trim(), ignoreCase = true) || it.id.contains(query.trim(), ignoreCase = true) }
                .map { ModRow(it) },
        )
        rows.scrollY = scroll
    }

    private fun toggle(mod: IgnorableMod) {
        if (!editable) return
        if (ignored.remove(mod.id)) return refresh(keepScroll = true)
        if (!mod.touchesWorld) {
            ignored.add(mod.id)
            return refresh(keepScroll = true)
        }
        val mc = Minecraft.getInstance()
        val body = if (mod.installed) "permalan.settings.ignored_mods.confirm.body" else "permalan.settings.ignored_mods.confirm.unknown"
        val confirm = HoplineConfirmScreen(
            { yes ->
                if (yes) ignored.add(mod.id)
                mc.show(this)
            },
            Component.translatable("permalan.settings.ignored_mods.confirm.title", mod.name),
            Component.translatable(body, mod.name),
            Component.translatable("permalan.settings.ignored_mods.confirm.yes"),
            Component.translatable("gui.cancel"),
        )
        mc.show(confirm)
        // The buttons wait a moment, so nobody clicks through the warning.
        confirm.setDelay(CONFIRM_DELAY_TICKS)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, 8, TEXT)
        var y = HINT_Y
        for (line in font.wrapLines(HINT, COLUMN_WIDTH.coerceAtMost(width - 30))) {
            guiGraphics.drawString(font, line, width / 2 - font.width(line) / 2, y, MUTED)
            y += LINE_HEIGHT
        }
        val loaded = mods
        val empty = when {
            loaded == null -> "permalan.settings.loading"
            loaded.isEmpty() -> "permalan.settings.ignored_mods.empty"
            list?.children()?.isEmpty() == true -> "permalan.settings.ignored_mods.no_match"
            else -> null
        }
        if (empty != null) {
            guiGraphics.drawCenteredString(
                font, Component.translatable(empty), width / 2, (listTop + listBottom - font.lineHeight) / 2, MUTED,
            )
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private inner class ModList(private val column: Int) :
        RowList<ModRow>(Minecraft.getInstance(), this@IgnoredModsScreen.width, listBottom - listTop, listTop, ITEM_HEIGHT) {
        override fun getRowWidth(): Int = column
    }

    private inner class ModRow(private val mod: IgnorableMod) : ContainerObjectSelectionList.Entry<ModRow>() {
        private val isIgnored = mod.id in ignored
        private val button: Button? = if (!editable) null else {
            Button.builder(
                Component.translatable(
                    if (isIgnored) "permalan.settings.ignored_mods.compare" else "permalan.settings.ignored_mods.ignore",
                ),
            ) { toggle(mod) }.bounds(0, 0, ROW_BUTTON_WIDTH, BUTTON_HEIGHT).build()
        }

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

        // [hovering] keeps the call apart from the "mouseX, mouseY, partialTick)" Stonecutter replacement.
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
            val textWidth = width - 8 - if (button != null) ROW_BUTTON_WIDTH + 6 else 0
            val firstY = top + (height - 2 * font.lineHeight - 1) / 2
            val secondY = firstY + font.lineHeight + 1

            val badge = when {
                !mod.touchesWorld -> ""
                mod.installed -> BADGE.string
                else -> BADGE_UNKNOWN.string
            }
            val badgeWidth = if (badge.isEmpty()) 0 else font.width(badge) + 6
            val name = font.ellipsize(mod.name, (textWidth - badgeWidth).coerceAtLeast(20))
            guiGraphics.drawString(font, name, left + 4, firstY, if (isIgnored) MUTED else TEXT, false)
            if (badge.isNotEmpty()) {
                guiGraphics.drawString(font, badge, left + 4 + font.width(name) + 6, firstY, HoplineUi.ORANGE, false)
            }

            val state = (if (isIgnored) STATE_IGNORED else STATE_COMPARED).string
            guiGraphics.drawString(font, state, left + 4, secondY, if (isIgnored) AMBER else GOOD, false)
            val detail = " · " + listOf(mod.id, mod.version).filter { it.isNotEmpty() }.joinToString(" ")
            val detailWidth = (textWidth - font.width(state)).coerceAtLeast(0)
            guiGraphics.drawString(font, font.ellipsize(detail, detailWidth), left + 4 + font.width(state), secondY, MUTED, false)

            if (button != null) {
                button.x = left + width - ROW_BUTTON_WIDTH - 2
                button.y = top + (height - BUTTON_HEIGHT) / 2
                button.render(guiGraphics, mouseX, mouseY, partialTick)
            }
        }

        override fun children(): List<GuiEventListener> = listOfNotNull(button)

        override fun narratables(): List<NarratableEntry> = listOfNotNull(button)
    }

    private companion object {
        const val COLUMN_WIDTH = 330
        const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        const val ROW_BUTTON_WIDTH = 74
        const val ITEM_HEIGHT = 28
        const val LINE_HEIGHT = 10
        const val HINT_Y = 22
        const val GAP = 6
        const val CONFIRM_DELAY_TICKS = 60
        val HINT: Component = Component.translatable("permalan.settings.ignored_mods.hint")
        val SEARCH: Component = Component.translatable("permalan.settings.ignored_mods.search")
        val BADGE: Component = Component.translatable("permalan.settings.ignored_mods.badge")
        val BADGE_UNKNOWN: Component = Component.translatable("permalan.settings.ignored_mods.badge_unknown")
        val STATE_IGNORED: Component = Component.translatable("permalan.settings.ignored_mods.state_ignored")
        val STATE_COMPARED: Component = Component.translatable("permalan.settings.ignored_mods.state_compared")
    }
}
