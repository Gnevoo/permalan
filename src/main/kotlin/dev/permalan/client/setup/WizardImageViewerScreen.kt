// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import dev.hopline.compat.blitTexture
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class WizardImageViewerScreen(
    private val parent: Screen,
    private val images: List<WizardImage>,
    index: Int,
) : WizardScreen(
    Component.translatable(images.getOrNull(index.coerceIn(0, max(0, images.lastIndex)))?.captionKey ?: "permalan.wizardimg.show")
) {

    companion object {
        private const val MARGIN = 30
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val ARROW_SIZE = 20
        private const val BACK_WIDTH = 100
        private const val IMAGE_BORDER_COLOR = HoplineUi.GRAY
        private const val CAPTION_COLOR = HoplineUi.CAPTION
    }

    private var imageIndex: Int = if (images.isEmpty()) 0 else index.coerceIn(0, images.lastIndex)
    private var imageX = 0
    private var imageY = 0
    private var imageW = 0
    private var imageH = 0
    private var captionY = 0
    private var controlsY = 0

    override fun init() {
        val img = images.getOrNull(imageIndex)
        val centerX = width / 2
        val bottomY = height - MARGIN - BUTTON_HEIGHT
        captionY = bottomY - 6 - font.lineHeight
        controlsY = bottomY
        imageW = 0
        imageH = 0
        if (img != null) {
            val areaW = width - 2 * MARGIN
            val areaTop = MARGIN
            val areaH = captionY - 4 - areaTop
            if (areaW > 0 && areaH > 0) {
                val scale = min(min(areaW.toDouble() / img.width, areaH.toDouble() / img.height), 1.0)
                imageW = max(1, (img.width * scale).roundToInt())
                imageH = max(1, (img.height * scale).roundToInt())
                imageX = MARGIN + (areaW - imageW) / 2
                imageY = areaTop + max(0, (areaH - imageH) / 2)
            }
        }

        addRenderableWidget(
            Button.builder(Component.translatable("gui.back")) {
                closeViewer()
            }.bounds(MARGIN, bottomY, BACK_WIDTH, BUTTON_HEIGHT).build()
        )
        if (images.size > 1) {
            addRenderableWidget(
                Button.builder(Component.literal("<")) { switchImage(-1) }
                    .bounds(centerX - 60, bottomY, ARROW_SIZE, ARROW_SIZE).build()
            )
            addRenderableWidget(
                Button.builder(Component.literal(">")) { switchImage(1) }
                    .bounds(centerX + 40, bottomY, ARROW_SIZE, ARROW_SIZE).build()
            )
        }
    }

    private fun switchImage(delta: Int) {
        if (images.isEmpty()) return
        imageIndex = ((imageIndex + delta) % images.size + images.size) % images.size
        rebuildWidgets()
    }

    private fun closeViewer() {
        Minecraft.getInstance().show(parent)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val img = images.getOrNull(imageIndex) ?: return
        val centerX = width / 2
        if (imageW > 0 && imageH > 0) {
            guiGraphics.blitTexture(img.texture, imageX, imageY, 0f, 0f, imageW, imageH, img.width, img.height, img.width, img.height)
            guiGraphics.fill(imageX - 1, imageY - 1, imageX + imageW + 1, imageY, IMAGE_BORDER_COLOR)
            guiGraphics.fill(imageX - 1, imageY + imageH, imageX + imageW + 1, imageY + imageH + 1, IMAGE_BORDER_COLOR)
            guiGraphics.fill(imageX - 1, imageY, imageX, imageY + imageH, IMAGE_BORDER_COLOR)
            guiGraphics.fill(imageX + imageW, imageY, imageX + imageW + 1, imageY + imageH, IMAGE_BORDER_COLOR)
        }
        guiGraphics.drawCenteredString(font, Component.translatable(img.captionKey), centerX, captionY, CAPTION_COLOR)
        if (images.size > 1) {
            val counter = Component.translatable("permalan.wizardimg.counter", imageIndex + 1, images.size)
            guiGraphics.drawCenteredString(font, counter, centerX, controlsY + 5, CAPTION_COLOR)
        }
    }

    override fun onClose() {
        closeViewer()
    }
}
