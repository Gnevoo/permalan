// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.hopline.compat.legacy.GuiGraphics
import dev.permalan.client.ui.WorldSettingsScreen
import dev.permalan.mc.gui.AbstractWidget
import dev.permalan.mc.gui.EditBox
import dev.permalan.mc.gui.ModernScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.FontRenderer
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.util.text.ITextComponent

/** The start of [text] that fits in [width]. */
internal fun FontRenderer.fitting(text: ITextComponent, width: Int): String = trimStringToWidth(text.unformattedText, width)

/** Tooltips and empty-box hints, drawn after the whole screen so that nothing covers a tooltip. */
object HoverTexts {
    private const val HINT_COLOR = 0xFF707070.toInt()

    @JvmStatic
    fun draw(screen: ModernScreen, mouseX: Int, mouseY: Int) {
        val font = Minecraft.getMinecraft().fontRenderer
        val shiftY = if (screen is WorldSettingsScreen) WorldSettingsScreen.TITLE_BAND else 0
        val widgets = screen.children().filterIsInstance<AbstractWidget>().filter { it.visible }
        for (box in widgets) {
            if (box !is EditBox || box.isFocused || box.value.isNotEmpty()) continue
            val text = font.trimStringToWidth(box.hint?.unformattedText ?: continue, box.width - 8)
            font.drawStringWithShadow(text, box.x + 4f, box.y + shiftY + (box.height - 8) / 2f, HINT_COLOR)
        }
        fun underMouse(w: AbstractWidget) = w.isMouseOver(mouseX.toDouble(), (mouseY - shiftY).toDouble())
        // Reached with the keyboard: next to the widget. A box being typed in would be covered by its own.
        val shown = widgets.filter { it.hoverText != null }
        val widget = shown.firstOrNull(::underMouse) ?: shown.firstOrNull { it.isFocused && it !is EditBox } ?: return
        val over = underMouse(widget)
        GuiGraphics().renderTooltip(
            font,
            widget.hoverText.text,
            if (over) mouseX else widget.x,
            if (over) mouseY else widget.y + shiftY + widget.height + 16,
        )
        GlStateManager.color(1f, 1f, 1f, 1f)
    }
}
