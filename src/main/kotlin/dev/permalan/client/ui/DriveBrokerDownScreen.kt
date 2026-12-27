// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.gdrive.DriveBroker
import dev.hopline.compat.drawCentered
import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * Shown when PermaLAN's Google Drive sign-in service does not answer while a world is opened or
 * joined. The world stays safe in Drive; the host can switch it to their own Apps Script in place.
 */
class DriveBrokerDownScreen(
    private val parent: Screen?,
    private val levelId: String?,
    private val cloudId: String?,
    private val retry: () -> Unit,
) : HoplineScreen(Component.translatable("permalan.drive.down.title")) {

    private var bodyLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var guestLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var titleY: Int = 0
    private var bodyY: Int = 0
    private var guestY: Int = 0
    private var statusY: Int = 0
    private var status: Component? = null
    private var checking: Boolean = false
    private var attemptId: Int = 0

    override fun init() {
        val lineHeight = font.lineHeight + 2
        val bodyWidth = minOf(width - 24, 340)
        bodyLabel = MultiLineLabel.create(font, Component.translatable("permalan.drive.down.body"), bodyWidth)
        guestLabel = if (levelId == null) {
            MultiLineLabel.create(font, Component.translatable("permalan.drive.down.guest_hint"), bodyWidth)
        } else {
            MultiLineLabel.EMPTY
        }
        val bodyHeight = bodyLabel.lineCount * lineHeight
        val guestHeight = if (guestLabel.lineCount == 0) 0 else guestLabel.lineCount * lineHeight + 6
        // Guests cannot switch someone else's world: only a world bound on this PC gets the guide button.
        val canSwitch = levelId != null && PermaLanClient.store.binding(levelId) != null
        val buttonCount = if (canSwitch) 3 else 2
        val buttonsHeight = buttonCount * BUTTON_HEIGHT + (buttonCount - 1) * BUTTON_GAP
        val total = 14 + 8 + bodyHeight + guestHeight + 16 + buttonsHeight + 8 + font.lineHeight
        var y = maxOf(12, (height - total) / 2)
        titleY = y
        y += 14 + 8
        bodyY = y
        y += bodyHeight
        guestY = y
        y += guestHeight
        val buttonsY = y + 16
        statusY = buttonsY + buttonsHeight + 8

        val bx = width / 2 - BUTTON_WIDTH / 2
        var by = buttonsY
        val retryButton = Button.builder(Component.translatable("permalan.drive.down.retry")) {
            checkAndRetry()
        }.bounds(bx, by, BUTTON_WIDTH, BUTTON_HEIGHT).build()
        retryButton.active = !checking
        addRenderableWidget(retryButton)
        by += BUTTON_HEIGHT + BUTTON_GAP
        if (canSwitch && levelId != null) {
            val id = levelId
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.drive.down.switch")) {
                    Minecraft.getInstance().show(DriveMigrateScreen(this, id, cloudId))
                }.bounds(bx, by, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
            )
            by += BUTTON_HEIGHT + BUTTON_GAP
        }
        addRenderableWidget(
            Button.builder(Component.translatable("gui.back")) {
                onClose()
            }.bounds(bx, by, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
        )
    }

    /** Checks the broker off the render thread: retries when it answers, otherwise says it is still down. */
    private fun checkAndRetry() {
        if (checking) return
        val myAttempt = ++attemptId
        checking = true
        status = null
        rebuildWidgets()
        Thread({
            val healthy = DriveBroker().healthy()
            Minecraft.getInstance().execute {
                if (attemptId != myAttempt) return@execute
                checking = false
                if (healthy) {
                    retry()
                } else {
                    status = Component.translatable("permalan.drive.down.still_down")
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-DriveHealth").apply { isDaemon = true }.start()
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val lineHeight = font.lineHeight + 2
        guiGraphics.drawCenteredString(font, title, centerX, titleY, HoplineScreen.TEXT)
        bodyLabel.drawCentered(guiGraphics, centerX, bodyY, lineHeight)
        if (guestLabel.lineCount > 0) guestLabel.drawCentered(guiGraphics, centerX, guestY, lineHeight)
        val st = status
        if (st != null) guiGraphics.drawCenteredString(font, st, centerX, statusY, HoplineScreen.ERROR)
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private companion object {
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val BUTTON_WIDTH = 220
        private const val BUTTON_GAP = 4
    }
}
