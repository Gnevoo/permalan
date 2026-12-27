// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import dev.hopline.compat.drawCentered
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component

/**
 * Shown to the host after the lease was taken over by another player (R3): the local client has
 * been disconnected from the world, and the only action is going back to the title screen.
 */
class LeaseLostScreen(
    private val worldName: String?,
    private val cloudId: String?,
) : HoplineScreen(Component.translatable("permalan.lease_lost.title")) {

    private var bodyLabel: MultiLineLabel? = null

    override fun init() {
        bodyLabel = MultiLineLabel.create(
            font,
            Component.translatable("permalan.lease_lost.body"),
            width / 2 + 60,
        )
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.lease_lost.back")) {
                Minecraft.getInstance().show(TitleScreen())
            }.bounds(width / 2 - 100, height - 40, 200, BUTTON_HEIGHT).build(),
        )
    }

    override fun shouldCloseOnEsc(): Boolean = false

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, height / 2 - 40, HoplineScreen.TEXT)
        bodyLabel?.drawCentered(guiGraphics, centerX, height / 2 - 16, 9)
    }

    private companion object {
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
    }
}
