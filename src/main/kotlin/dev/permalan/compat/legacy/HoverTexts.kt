// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.hopline.compat.legacy.GuiGraphics
import dev.permalan.client.ui.WorldSettingsScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.WeakHashMap

/** The start of [text] that fits in [width]. */
internal fun Font.fitting(text: Component, width: Int): String =
    //? if >=1.16 {
    substrByWidth(text, width).string
    //?} else
    /*substrByWidth(text.string, width)*/

/**
 * Tooltips and empty-box hints for vanilla widgets, which only have their own from Minecraft 1.19.4 on.
 * Drawn after the whole screen, so nothing covers a tooltip.
 */
object HoverTexts {
    private const val TOOLTIP_WIDTH = 170
    private const val HINT_COLOR = 0xFF707070.toInt()

    /** Only touched on the render thread. */
    private val tooltips = WeakHashMap<AbstractWidget, Component>()
    private val hints = WeakHashMap<EditBox, Component>()

    fun setTooltip(widget: AbstractWidget, text: Component?) {
        if (text == null) tooltips.remove(widget) else tooltips[widget] = text
    }

    fun setHint(box: EditBox, text: Component) {
        hints[box] = text
    }

    @JvmStatic
    fun draw(screen: Screen, guiGraphics: GuiGraphics) {
        if (tooltips.isEmpty() && hints.isEmpty()) return
        val mc = Minecraft.getInstance()
        val font = mc.font
        val shiftY = if (screen is WorldSettingsScreen) WorldSettingsScreen.TITLE_BAND else 0
        val widgets = screen.children().filterIsInstance<AbstractWidget>().filter { it.visible }
        for (box in widgets) {
            if (box !is EditBox || box.isFocused || box.value.isNotEmpty()) continue
            val hint = hints[box] ?: continue
            val text = font.fitting(hint, box.width - 8)
            guiGraphics.drawString(font, text, box.x + 4, box.y + shiftY + (box.height - 8) / 2, HINT_COLOR, true)
        }
        val mouseX = (mc.mouseHandler.xpos() * mc.window.guiScaledWidth / mc.window.screenWidth.coerceAtLeast(1)).toInt()
        val mouseY = (mc.mouseHandler.ypos() * mc.window.guiScaledHeight / mc.window.screenHeight.coerceAtLeast(1)).toInt()
        fun underMouse(w: AbstractWidget) =
            mouseX >= w.x && mouseX < w.x + w.width && mouseY >= w.y + shiftY && mouseY < w.y + shiftY + w.height
        //? if >=1.18 {
        val shown = widgets.filter { it in tooltips && it.isHoveredOrFocused }
        //?} else
        /*val shown = widgets.filter { it in tooltips && it.isHovered() } // the same under its older name*/
        // Reached with the keyboard: next to the widget. A box being typed in would be covered by its own.
        val widget = shown.firstOrNull(::underMouse) ?: shown.firstOrNull { it.isFocused && it !is EditBox } ?: return
        val lines = font.split(tooltips.getValue(widget), TOOLTIP_WIDTH)
        val x = if (underMouse(widget)) mouseX else widget.x
        val y = if (underMouse(widget)) mouseY else widget.y + shiftY + widget.height + 16
        //? if >=1.16 {
        screen.renderTooltip(guiGraphics.pose(), lines, x, y)
        //?} else
        /*screen.renderTooltip(lines, x, y)*/
    }
}
