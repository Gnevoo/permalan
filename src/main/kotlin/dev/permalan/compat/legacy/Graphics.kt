// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

//? if >=1.16
import com.mojang.blaze3d.vertex.PoseStack
import dev.hopline.compat.legacy.GuiGraphics
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
//? if >=1.19.4 {
import net.minecraft.client.gui.components.Renderable as Widget
//?} else if >=1.14 {
/*import net.minecraft.client.gui.components.Widget
*///?} else {
/*import net.minecraft.client.gui.components.AbstractSelectionList
import net.minecraft.client.gui.components.AbstractWidget
*///?}
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

// This package is only compiled before Minecraft 1.20 (see the build scripts): it stands in for what newer
// versions have, with the same names, so the screens stay the same. Hopline's own stand-ins cover the rest.

fun GuiGraphics.drawString(font: Font, text: String, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

fun GuiGraphics.drawString(font: Font, text: Component, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

// Before 1.16 text ready to draw is a String, as above.
//? if >=1.16 {
fun GuiGraphics.drawString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color, true)

fun GuiGraphics.drawCenteredString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) =
    drawString(font, text, x - font.width(text) / 2, y, color, true)
//?}

fun GuiGraphics.renderOutline(x: Int, y: Int, width: Int, height: Int, color: Int) {
    fill(x, y, x + width, y + 1, color)
    fill(x, y + height - 1, x + width, y + height, color)
    fill(x, y + 1, x + 1, y + height - 1, color)
    fill(x + width - 1, y + 1, x + width, y + height - 1, color)
}

@Suppress("UnusedReceiverParameter")
fun GuiGraphics.guiWidth(): Int = Minecraft.getInstance().window.guiScaledWidth

//? if >=1.14 {
/** Widgets and lists still draw on a bare PoseStack, or on nothing before 1.16. */
fun Widget.render(@Suppress("UNUSED_PARAMETER") guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) =
    //? if >=1.16 {
    render(guiGraphics.pose(), mouseX, mouseY, partialTick)
    //?} else
    /*render(mouseX, mouseY, partialTick)*/
//?} else {
/*fun AbstractWidget.render(@Suppress("UNUSED_PARAMETER") guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) =
    render(mouseX, mouseY, partialTick)

fun AbstractSelectionList.render(@Suppress("UNUSED_PARAMETER") guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) =
    render(mouseX, mouseY, partialTick)
*///?}
