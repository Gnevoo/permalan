// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.hopline.compat.legacy.GuiGraphics
import dev.hopline.mc.Component
import dev.hopline.mc.Font
import dev.hopline.mc.lineHeight
import dev.hopline.mc.split
import dev.hopline.mc.width
import dev.permalan.mc.gui.AbstractWidget
import dev.permalan.mc.gui.EditBox

// The 1.12.2 version of src/main/kotlin/dev/permalan/compat/legacy/Widgets.kt, on dev.permalan.mc.gui.

typealias Tooltip = dev.permalan.mc.gui.Tooltip

fun AbstractWidget.setTooltip(tooltip: Tooltip?) {
    hoverText = tooltip
}

/** Grey text shown while the box is empty and not being typed in. */
fun EditBox.setHint(text: Component) {
    hint = text
}

/** A widget that draws all of itself, as the ones of newer versions do. */
abstract class DrawnWidget(x: Int, y: Int, width: Int, height: Int, message: Component) :
    AbstractWidget(x, y, width, height, message) {

    abstract override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float)

    abstract fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput)
}

/** The same for a button. */
abstract class AbstractButton(x: Int, y: Int, width: Int, height: Int, message: Component) :
    dev.permalan.mc.gui.AbstractButton(x, y, width, height, message) {

    protected fun defaultButtonNarrationText(@Suppress("UNUSED_PARAMETER") output: NarrationElementOutput) = Unit

    abstract override fun renderWidget(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float)

    abstract fun updateWidgetNarration(output: NarrationElementOutput)
}

/** Wrapped text, as tall as its lines. */
class MultiLineTextWidget(x: Int, y: Int, message: Component, private val font: Font) :
    DrawnWidget(x, y, 0, 0, message) {

    private var lines = font.split(message, Int.MAX_VALUE)

    init {
        active = false
        measure()
    }

    fun setMaxWidth(maxWidth: Int): MultiLineTextWidget {
        lines = font.split(message, maxWidth)
        measure()
        return this
    }

    private fun measure() {
        width = lines.maxOfOrNull { font.width(it) } ?: 0
        height = lines.size * font.lineHeight
    }

    override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        lines.forEachIndexed { i, line -> guiGraphics.drawString(font, line, x, y + i * font.lineHeight, WHITE, true) }
    }

    override fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput) = Unit

    private companion object {
        private const val WHITE = 0xFFFFFFFF.toInt()
    }
}
