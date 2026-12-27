// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.show
import dev.permalan.client.setup.prettyWorldName
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/** "Delete" in Multiplayer on a permanent world of this player: only the entry, or the world? */
class DeleteChoiceScreen(
    private val parent: Screen,
    private val levelId: String,
    private val cloudId: String,
    private val fromList: Runnable,
) : HoplineScreen(Component.translatable("permalan.delete.choice.title", prettyWorldName(levelId))) {

    override fun init() {
        val bottomY = height - 28
        val stack = BUTTON_HEIGHT + GAP
        addCenteredButton(Component.translatable("permalan.delete.choice.list"), bottomY - 2 * stack) {
            fromList.run()
        }
        addCenteredButton(
            Component.translatable("permalan.delete.button").withStyle(ChatFormatting.RED),
            bottomY - stack,
        ) {
            Minecraft.getInstance().show(DeleteWorldScreen(parent, levelId, cloudId, prettyWorldName(levelId)))
        }
        val cancel = addCenteredButton(Component.translatable("gui.cancel"), bottomY) {
            onClose()
        }
        setInitialFocus(cancel)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)
        val textWidth = minOf(width - 32, MAX_TEXT_WIDTH).coerceAtLeast(60)
        val textLines = font.wrapLines(Component.translatable("permalan.delete.choice.text"), textWidth)
        textLines.forEachIndexed { i, line ->
            guiGraphics.drawString(font, line, centerX - font.width(line) / 2, BODY_Y + i * LINE_STEP, HoplineScreen.TEXT)
        }
        val hintY = BODY_Y + (textLines.size + 1) * LINE_STEP
        val hintLines = font.wrapLines(Component.translatable("permalan.delete.choice.list_hint"), textWidth)
        hintLines.forEachIndexed { i, line ->
            guiGraphics.drawString(font, line, centerX - font.width(line) / 2, hintY + i * LINE_STEP, HoplineScreen.MUTED)
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun addCenteredButton(label: Component, y: Int, action: () -> Unit): Button {
        val w = minOf(width - 24, maxOf(BUTTON_WIDTH, font.width(label.string) + 20))
        val button = Button.builder(label) { action() }
            .bounds(width / 2 - w / 2, y, w, BUTTON_HEIGHT).build()
        addRenderableWidget(button)
        return button
    }

    private companion object {
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val GAP = 4
        private const val TITLE_Y = 16
        private const val BODY_Y = 40
        private const val LINE_STEP = 10
        private const val MAX_TEXT_WIDTH = 420
    }
}
