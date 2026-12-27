// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

//? if >=1.16
import com.mojang.blaze3d.vertex.PoseStack
import dev.hopline.compat.legacy.GuiGraphics
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.EditBox
//? if <1.14
/*import net.minecraft.client.gui.components.events.GuiEventListener*/
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
//? if >=1.14 {
import net.minecraft.client.gui.components.AbstractButton as VanillaButton
import net.minecraft.client.gui.components.AbstractWidget as VanillaWidget
//?}
import net.minecraft.client.gui.components.ContainerObjectSelectionList as VanillaList

/** Grey text shown while the box is empty and not being typed in. */
fun EditBox.setHint(text: Component) = HoverTexts.setHint(this, text)

//? if <1.14 {
/*/^* 1.14's widget: its `renderButton` is the part to change. ^/
abstract class VanillaWidget(x: Int, y: Int, width: Int, height: Int, message: String) :
    net.minecraft.client.gui.components.AbstractWidget(0, x, y, width, height, message) {

    final override fun render(mouseX: Int, mouseY: Int, partialTick: Float) {
        if (!visible) return
        isHovered = isMouseOver(mouseX.toDouble(), mouseY.toDouble())
        renderButton(mouseX, mouseY, partialTick)
    }

    open fun renderButton(mouseX: Int, mouseY: Int, partialTick: Float) = super.render(mouseX, mouseY, partialTick)

    fun getHeight(): Int = height

    /^* Only text boxes can be reached with the keyboard in 1.13. ^/
    open fun isFocused(): Boolean = false

    fun isMouseOver(mouseX: Double, mouseY: Double): Boolean =
        mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height
}

abstract class VanillaButton(x: Int, y: Int, width: Int, height: Int, message: String) : VanillaWidget(x, y, width, height, message) {
    abstract fun onPress()

    override fun onClick(mouseX: Double, mouseY: Double) = onPress()
}

val net.minecraft.client.gui.components.AbstractWidget.isFocused: Boolean get() = (this as? VanillaWidget)?.isFocused() == true
*///?}

/** A widget that draws all of itself, as the ones of newer versions do. */
abstract class DrawnWidget(x: Int, y: Int, width: Int, height: Int, message: Component) :
    VanillaWidget(x, y, width, height, /*? if >=1.16 {*/message/*?} else {*//*message.coloredString*//*?}*/) {

    abstract fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float)

    //? if <1.19.4
    /*abstract fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput)*/

    //? if >=1.16 {
    final override fun /*? if >=1.19.4 {*/renderWidget/*?} else {*//*renderButton*//*?}*/(poseStack: PoseStack, mouseX: Int, mouseY: Int, partialTick: Float) =
        renderWidget(GuiGraphics(poseStack), mouseX, mouseY, partialTick)
    //?} else {
    /*final override fun renderButton(mouseX: Int, mouseY: Int, partialTick: Float) =
        renderWidget(GuiGraphics(), mouseX, mouseY, partialTick)
    *///?}

    //? if >=1.17 && <1.19.4 {
    /*final override fun updateNarration(narrationElementOutput: NarrationElementOutput) =
        updateWidgetNarration(narrationElementOutput)
    *///?}
}

/** The same for a button. */
abstract class AbstractButton(x: Int, y: Int, width: Int, height: Int, message: Component) :
    VanillaButton(x, y, width, height, /*? if >=1.16 {*/message/*?} else {*//*message.coloredString*//*?}*/) {

    //? if >=1.18 && <1.19.4 {
    /*fun isHovered(): Boolean = isHovered
    *///?} else if <1.17 {
    /*/^* The message is what is read aloud here, and it is enough. ^/
    protected fun defaultButtonNarrationText(@Suppress("UNUSED_PARAMETER") output: NarrationElementOutput) = Unit
    *///?}

    abstract fun renderWidget(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float)

    //? if <1.19.4
    /*abstract fun updateWidgetNarration(output: NarrationElementOutput)*/

    //? if >=1.16 {
    final override fun /*? if >=1.19.4 {*/renderWidget/*?} else {*//*renderButton*//*?}*/(poseStack: PoseStack, mouseX: Int, mouseY: Int, partialTick: Float) =
        renderWidget(GuiGraphics(poseStack), mouseX, mouseY, partialTick)
    //?} else {
    /*final override fun renderButton(mouseX: Int, mouseY: Int, partialTick: Float) =
        renderWidget(GuiGraphics(), mouseX, mouseY, partialTick)
    *///?}

    //? if >=1.17 && <1.19.4 {
    /*final override fun updateNarration(narrationElementOutput: NarrationElementOutput) =
        updateWidgetNarration(narrationElementOutput)
    *///?}
}

/** Only the rows: the lists themselves extend Hopline's RowList. */
abstract class ContainerObjectSelectionList private constructor() {
    abstract class Entry<E : VanillaList.Entry<E>> : VanillaList.Entry<E>() {
        //? if <1.17
        /*abstract fun narratables(): List<NarratableEntry>*/

        //? if <1.14 {
        /*abstract fun children(): List<GuiEventListener>

        final override fun render(width: Int, height: Int, mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) =
            render(GuiGraphics(), index, y, x, width, height, mouseX, mouseY, hovering, partialTick)

        // Rows pass nothing on to their buttons by themselves in 1.13
        override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean =
            children().any { it.mouseClicked(mouseX, mouseY, button) }

        override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean =
            children().count { it.mouseReleased(mouseX, mouseY, button) } > 0
        *///?}

        abstract fun render(
            guiGraphics: GuiGraphics,
            index: Int,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        )

        //? if >=1.14 {
        final override fun render(
            //? if >=1.16
            poseStack: PoseStack,
            index: Int,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) = render(GuiGraphics(/*? if >=1.16 {*/poseStack/*?}*/), index, top, left, width, height, mouseX, mouseY, hovering, partialTick)
        //?}
    }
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
