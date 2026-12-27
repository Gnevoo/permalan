// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.permalan.mods.ModVerdict
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

/**
 * Shown when the local mod list differs from the one stored in the cloud for a world.
 * Block offers only going back; Warn lets the player continue anyway or cancel.
 */
class ModMismatchScreen(
    private val parent: Screen?,
    private val verdict: ModVerdict,
    private val onContinue: () -> Unit,
    private val onCancel: () -> Unit,
    private val onRemove: (() -> Unit)? = null,
) : HoplineScreen(titleFor(verdict)) {

    override fun init() {
        val buttonY = height - 30
        when (verdict) {
            is ModVerdict.Block -> {
                val onRemove = onRemove
                if (onRemove != null) {
                    addRenderableWidget(
                        Button.builder(Component.translatable("permalan.mods.remove.button")) {
                            onRemove()
                        }.bounds(width / 2 - 155, buttonY, 150, BUTTON_HEIGHT).build(),
                    )
                    addRenderableWidget(
                        Button.builder(Component.translatable("permalan.mods.back")) {
                            onCancel()
                        }.bounds(width / 2 + 5, buttonY, 150, BUTTON_HEIGHT).build(),
                    )
                } else {
                    addRenderableWidget(
                        Button.builder(Component.translatable("permalan.mods.back")) {
                            onCancel()
                        }.bounds(width / 2 - 100, buttonY, 200, BUTTON_HEIGHT).build(),
                    )
                }
            }
            is ModVerdict.Warn -> {
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.mods.continue")) {
                        onContinue()
                    }.bounds(width / 2 - 155, buttonY, 150, BUTTON_HEIGHT).build(),
                )
                addRenderableWidget(
                    Button.builder(Component.translatable("gui.cancel")) {
                        onCancel()
                    }.bounds(width / 2 + 5, buttonY, 150, BUTTON_HEIGHT).build(),
                )
            }
            ModVerdict.Ok -> {}
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, NORMAL_COLOR)
        val lines = when (verdict) {
            is ModVerdict.Warn -> verdict.lines
            is ModVerdict.Block -> verdict.lines
            ModVerdict.Ok -> emptyList()
        }
        var y = LINES_Y
        lines.forEachIndexed { index, line ->
            val color = if (verdict is ModVerdict.Block && index == 0) BLOCK_COLOR else NORMAL_COLOR
            for (wrapped in font.split(line, width - 60)) {
                drawCenteredLine(guiGraphics, wrapped, centerX, y, color)
                y += LINE_HEIGHT
            }
        }
    }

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
        private const val TITLE_Y = 20
        private const val LINES_Y = 50
        private const val LINE_HEIGHT = 11
        private const val BLOCK_COLOR = HoplineUi.BLOCK
        private const val NORMAL_COLOR = HoplineScreen.TEXT

        private fun titleFor(verdict: ModVerdict): Component = when (verdict) {
            is ModVerdict.Warn -> verdict.title
            is ModVerdict.Block -> verdict.title
            ModVerdict.Ok -> Component.empty()
        }
    }
}
