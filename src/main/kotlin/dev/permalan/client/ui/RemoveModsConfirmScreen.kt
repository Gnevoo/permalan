// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

/**
 * Three-step confirmation before removing mods from a world (host only).
 * Step 1 lists the mods, step 2 warns about permanent deletion and step 3 asks
 * for final confirmation before a backup is made and the mods are removed.
 */
class RemoveModsConfirmScreen(
    private val parent: Screen?,
    private val modsText: String,
    private val onConfirmed: () -> Unit,
    private val onCancel: () -> Unit,
    private val step: Int = 1,
) : HoplineScreen(Component.translatable("permalan.mods.remove.step$step.title")) {

    override fun init() {
        val buttonY = height - 30
        val leftLabel = if (step < 3) "permalan.mods.remove.next" else "permalan.mods.remove.confirm"
        addRenderableWidget(
            Button.builder(Component.translatable(leftLabel)) {
                if (step < 3) {
                    Minecraft.getInstance().show(RemoveModsConfirmScreen(parent, modsText, onConfirmed, onCancel, step + 1))
                } else {
                    onConfirmed()
                }
            }.bounds(width / 2 - 155, buttonY, 150, BUTTON_HEIGHT).build(),
        )
        addRenderableWidget(
            Button.builder(Component.translatable("gui.cancel")) {
                onCancel()
            }.bounds(width / 2 + 5, buttonY, 150, BUTTON_HEIGHT).build(),
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, NORMAL_COLOR)
        val body = Component.translatable("permalan.mods.remove.step$step.body", *bodyArgs())
        val color = if (step == 2) BLOCK_COLOR else NORMAL_COLOR
        var y = BODY_Y
        for (wrapped in font.split(body, width - 60)) {
            drawCenteredLine(guiGraphics, wrapped, centerX, y, color)
            y += LINE_HEIGHT
        }
    }

    private fun bodyArgs(): Array<Any> = if (step == 1) arrayOf(modsText) else emptyArray()

    private fun drawCenteredLine(
        guiGraphics: GuiGraphics,
        text: FormattedCharSequence,
        centerX: Int,
        y: Int,
        color: Int,
    ) {
        guiGraphics.drawString(font, text, centerX - font.width(text) / 2, y, color)
    }

    override fun onClose() {
        onCancel()
    }

    private companion object {
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val TITLE_Y = 30
        private const val BODY_Y = 60
        private const val LINE_HEIGHT = 11
        private const val BLOCK_COLOR = HoplineUi.BLOCK
        private const val NORMAL_COLOR = HoplineScreen.TEXT
    }
}
