// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.permalan.client.PermaLanClient
import dev.permalan.client.setup.GoogleSetupScreen
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.drawLeft
import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component

/**
 * Guide shown by [DriveBrokerDownScreen] to move a world from PermaLAN's Google Drive sign-in
 * service to the player's own Apps Script bridge, keeping the same Drive folder and cloud id.
 */
class DriveMigrateScreen(
    private val parent: Screen?,
    private val levelId: String,
    private val cloudId: String?,
) : HoplineScreen(Component.translatable("permalan.drive.migrate.title")) {

    private var done: Boolean = false
    private var stepLabels: List<MultiLineLabel> = emptyList()
    private var doneLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var titleY: Int = 0
    private var bodyY: Int = 0

    override fun init() {
        val lineHeight = font.lineHeight + 2
        val centerX = width / 2
        val bodyWidth = minOf(width - 24, 340)
        if (done) {
            stepLabels = emptyList()
            doneLabel = MultiLineLabel.create(
                font,
                colored(Component.translatable("permalan.drive.migrate.done"), HoplineUi.SUCCESS),
                bodyWidth,
            )
        } else {
            doneLabel = MultiLineLabel.EMPTY
            stepLabels = (1..5).map { n ->
                MultiLineLabel.create(
                    font,
                    colored(
                        Component.literal("$n. ").append(Component.translatable("permalan.drive.migrate.step$n")),
                        0xFFE0E0E0.toInt(),
                    ),
                    bodyWidth,
                )
            }
        }
        val bodyHeight = if (done) {
            doneLabel.lineCount * lineHeight
        } else {
            stepLabels.sumOf { it.lineCount * lineHeight + STEP_GAP } - STEP_GAP
        }
        val buttonsHeight = if (done) BUTTON_HEIGHT else 2 * BUTTON_HEIGHT + BUTTON_GAP
        val total = 14 + 8 + bodyHeight + 16 + buttonsHeight
        val startY = maxOf(12, (height - total) / 2)
        titleY = startY
        bodyY = startY + 14 + 8
        val buttonsY = bodyY + bodyHeight + 16
        val bx = centerX - BUTTON_WIDTH / 2
        if (done) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.drive.migrate.title_back")) {
                    Minecraft.getInstance().show(TitleScreen())
                }.bounds(bx, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
            )
        } else {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.drive.migrate.setup")) {
                    startSetup()
                }.bounds(bx, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
            )
            addRenderableWidget(
                Button.builder(Component.translatable("gui.back")) {
                    onClose()
                }.bounds(bx, buttonsY + BUTTON_HEIGHT + BUTTON_GAP, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
            )
        }
    }

    private fun startSetup() {
        val store = PermaLanClient.store
        Minecraft.getInstance().show(
            GoogleSetupScreen(
                this,
                levelId,
                store,
                onConnected = { acc ->
                    val cid = PermaLanClient.store.binding(levelId)?.cloudId ?: cloudId
                    if (cid != null) PermaLanClient.store.bindRemote(levelId, acc.id, cid)
                    done = true
                    rebuildWidgets()
                },
            ),
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val lineHeight = font.lineHeight + 2
        guiGraphics.drawCenteredString(font, title, centerX, titleY, HoplineScreen.TEXT)
        if (done) {
            doneLabel.drawCentered(guiGraphics, centerX, bodyY, lineHeight)
        } else {
            val left = centerX - minOf(width - 24, 340) / 2
            var y = bodyY
            for (label in stepLabels) {
                label.drawLeft(guiGraphics, left, y, lineHeight)
                y += label.lineCount * lineHeight + STEP_GAP
            }
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private companion object {
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val BUTTON_WIDTH = 220
        private const val BUTTON_GAP = 4
        private const val STEP_GAP = 6
    }
}
