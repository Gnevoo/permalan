// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import dev.permalan.client.ClientSettings
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * PermaLAN's page in Hopline's settings screen: a centred column of buttons for the cloud accounts,
 * the backups on this PC and the debug-mode toggle. Opens without being in a world.
 */
class PermaLanSettingsScreen(private val parent: Screen?) :
    HoplineScreen(Component.translatable("permalan.settings.page.title")) {

    override fun init() {
        val left = width / 2 - BUTTON_WIDTH / 2
        var y = TOP

        addRenderableWidget(
            Button.builder(Component.translatable("permalan.settings.accounts")) {
                Minecraft.getInstance().show(AccountsScreen(this))
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("permalan.settings.accounts.tooltip")))
                .build(),
        )
        y += BUTTON_HEIGHT + GAP

        addRenderableWidget(
            Button.builder(Component.translatable("permalan.worlds.button")) {
                Minecraft.getInstance().show(PermanentWorldsScreen(this))
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build(),
        )
        y += BUTTON_HEIGHT + GAP

        addRenderableWidget(
            Button.builder(Component.translatable("permalan.backups.open")) {
                dev.permalan.client.Backups.open(this)
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("permalan.settings.backups.tooltip")))
                .build(),
        )
        y += BUTTON_HEIGHT + GAP

        addRenderableWidget(
            Button.builder(updateWhilePlayingLabel()) { pressed ->
                ClientSettings.updateWhilePlaying = !ClientSettings.updateWhilePlaying
                pressed.message = updateWhilePlayingLabel()
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("permalan.settings.update_playing.tooltip")))
                .build(),
        )
        y += BUTTON_HEIGHT + GAP

        addRenderableWidget(
            Button.builder(PermaLanStatus.debugButtonLabel()) { pressed ->
                ClientSettings.debugMode = !ClientSettings.debugMode
                pressed.message = PermaLanStatus.debugButtonLabel()
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("permalan.settings.debug.tooltip")))
                .build(),
        )
        y += BUTTON_HEIGHT + GAP

        addRenderableWidget(
            Button.builder(Component.translatable("gui.done")) {
                onClose()
            }.bounds(left, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("permalan.settings.done.tooltip")))
                .build(),
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, TITLE_Y, HoplineScreen.TEXT)
    }

    private fun updateWhilePlayingLabel(): Component = Component.translatable(
        if (ClientSettings.updateWhilePlaying) "permalan.settings.update_playing.on" else "permalan.settings.update_playing.off",
    )

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private companion object {
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val GAP = 4
        private const val TITLE_Y = 16
        private const val TOP = 40
    }
}
