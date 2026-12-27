// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.hopline.compat.legacy.GuiGraphics
import dev.hopline.mc.Component
import dev.hopline.mc.Font
import dev.hopline.mc.FormattedCharSequence
import dev.hopline.mc.width
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.ScaledResolution

// The 1.12.2 version of src/main/kotlin/dev/permalan/compat/legacy/Graphics.kt.

fun GuiGraphics.drawString(font: Font, text: String, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

fun GuiGraphics.drawString(font: Font, text: Component, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

fun GuiGraphics.drawString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

fun GuiGraphics.drawCenteredString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) =
    drawString(font, text, x - font.width(text) / 2, y, color, true)

fun GuiGraphics.renderOutline(x: Int, y: Int, width: Int, height: Int, color: Int) {
    fill(x, y, x + width, y + 1, color)
    fill(x, y + height - 1, x + width, y + height, color)
    fill(x, y + 1, x + 1, y + height - 1, color)
    fill(x + width - 1, y + 1, x + width, y + height - 1, color)
}

@Suppress("UnusedReceiverParameter")
fun GuiGraphics.guiWidth(): Int = ScaledResolution(Minecraft.getMinecraft()).scaledWidth
