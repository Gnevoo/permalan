// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.show
import dev.permalan.compat.PlainScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.Locale

class CloudSaveScreen(
    private val next: Screen?,
) : PlainScreen(Component.translatable("permalan.exit.title")) {

    override fun shouldCloseOnEsc(): Boolean = false

    override fun tick() {
        ExitSync.checkTimeout()
        val sync = ExitSync.snapshot()
        if (sync.finished || !sync.running) {
            val quit = ExitSync.takeQuitAfterSync()
            ExitSync.consumeFinished()
            val mc = Minecraft.getInstance()
            if (quit) {
                PermaLanClient.allowStopNow()
                mc.stop()
            } else {
                mc.show(next)
            }
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        //? if <1.20.2
        /*renderBackground(guiGraphics)*/
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val centerY = height / 2

        guiGraphics.drawCenteredString(font, title, centerX, centerY - 28, 0xFFFFFFFF.toInt())

        val barWidth = 200
        val barHeight = 10
        val barX = centerX - barWidth / 2
        val barY = centerY - 6

        guiGraphics.fill(barX - 1, barY - 1, barX + barWidth + 1, barY + barHeight + 1, 0xFF404040.toInt())
        guiGraphics.fill(barX, barY, barX + barWidth, barY + barHeight, 0xFF1A1A1A.toInt())

        val sync = ExitSync.snapshot()
        val now = System.currentTimeMillis()
        val done = sync.doneBytes
        val total = sync.totalBytes
        if (total > 0L) {
            val fraction = (done.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
            val fillWidth = (barWidth * fraction).toInt().coerceIn(0, barWidth)
            guiGraphics.fill(barX, barY, barX + fillWidth, barY + barHeight, 0xFF55CC55.toInt())

            val progressText = Component.translatable("permalan.exit.progress", mb(done), mb(total))
            guiGraphics.drawCenteredString(font, progressText, centerX, barY + barHeight + 10, 0xFFCCCCCC.toInt())
        } else {
            val span = 40
            val pos = ((now / 20L) % (barWidth + span).toLong()).toInt() - span
            val x0 = (barX + pos).coerceIn(barX, barX + barWidth)
            val x1 = (barX + pos + span).coerceIn(barX, barX + barWidth)
            if (x1 > x0) {
                guiGraphics.fill(x0, barY, x1, barY + barHeight, 0xFF55CC55.toInt())
            }
        }

        var infoY = barY + barHeight + 24
        val lineHeight = font.lineHeight + 2
        val retryText: Component? = when {
            sync.retryAtMillis > now -> {
                val secs = ((sync.retryAtMillis - now + 999L) / 1000L).coerceAtLeast(1L)
                Component.translatable(
                    "permalan.exit_sync.retry_wait",
                    sync.attempt,
                    sync.maxAttempts,
                    secs,
                    sync.attemptError ?: "",
                )
            }
            sync.attempt > 1 -> Component.translatable(
                "permalan.exit_sync.attempt",
                sync.attempt,
                sync.maxAttempts,
                sync.attemptError ?: "",
            )
            else -> null
        }
        if (retryText != null) {
            val wrapWidth = (width - 40).coerceAtLeast(80)
            val label = MultiLineLabel.create(font, colored(retryText, HoplineUi.WARN), wrapWidth)
            label.drawCentered(guiGraphics, centerX, infoY, lineHeight)
            infoY += label.lineCount * lineHeight
        }

        if (sync.timedOut) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.exit.timeout"),
                centerX,
                infoY,
                0xFFFF5555.toInt(),
            )
        }
    }

    private fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))
}
