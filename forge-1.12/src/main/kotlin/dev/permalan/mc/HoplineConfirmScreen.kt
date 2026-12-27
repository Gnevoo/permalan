// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import dev.hopline.compat.drawCentered
import dev.hopline.compat.legacy.GuiGraphics
import dev.hopline.compat.multiLineLabel
import dev.hopline.mc.Component
import dev.hopline.mc.MultiLineLabel
import dev.permalan.mc.gui.Button
import dev.permalan.mc.gui.HoplineScreen

/** A yes/no question. [callback] receives true for yes, false for no and for Escape. */
class HoplineConfirmScreen(
    private val callback: (Boolean) -> Unit,
    title: Component,
    private val message: Component,
    private val yes: Component,
    private val no: Component,
) : HoplineScreen(title) {
    private var text: MultiLineLabel? = null
    private var delay = 0
    private val answers = ArrayList<Button>()

    /** Nobody can answer for these ticks: what it asks has to be read. */
    fun setDelay(ticks: Int) {
        delay = ticks
        answers.forEach { it.active = ticks <= 0 }
    }

    override fun tick() {
        if (delay > 0) setDelay(delay - 1)
    }

    override fun init() {
        val label = multiLineLabel(font, width - 50, 12, message)
        text = label
        val y = (TEXT_Y + 20 + label.lineCount() * LINE).coerceIn(height / 6 + 96, (height - 24).coerceAtLeast(height / 6 + 96))
        answers.clear()
        answers += addRenderableWidget(Button.builder(yes) { callback(true) }.bounds(width / 2 - 155, y, 150, 20).build())
        answers += addRenderableWidget(Button.builder(no) { callback(false) }.bounds(width / 2 + 5, y, 150, 20).build())
        setDelay(delay)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, TITLE_Y, TEXT)
        text?.drawCentered(guiGraphics, width / 2, TEXT_Y, LINE)
    }

    override fun onClose() = callback(false)

    private companion object {
        private const val TITLE_Y = 50
        private const val TEXT_Y = 70
        private const val LINE = 9
    }
}
