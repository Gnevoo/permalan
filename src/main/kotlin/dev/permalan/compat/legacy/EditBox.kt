// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

//? if >=1.13 && <1.14 {
/*import dev.hopline.compat.legacy.GuiGraphics
import dev.hopline.compat.legacy.TextInput
import net.minecraft.client.gui.Font
import net.minecraft.network.chat.Component
import net.minecraft.client.gui.components.EditBox as VanillaBox

/^* Minecraft 1.13's text box is no widget: this one is, so that it can go wherever the newer ones do. ^/
class EditBox(font: Font, x: Int, y: Int, width: Int, height: Int, label: Component) :
    DrawnWidget(x, y, width, height, label), TextInput {

    override val reachable: Boolean get() = visible
    private val box = VanillaBox(0, font, x, y, width, height)

    var value: String
        @JvmName("text") get() = box.value
        @JvmName("text") set(value) {
            box.value = value
        }

    fun setValue(value: String) {
        box.value = value
    }

    override fun isFocused(): Boolean = box.isFocused

    fun setFocus(focused: Boolean) = box.setFocus(focused)

    fun setMaxLength(length: Int) = box.setMaxLength(length)

    fun setEditable(editable: Boolean) = box.setEditable(editable)

    fun setResponder(action: (String) -> Unit) = box.setResponder { _, text -> action(text) }

    fun setTextColor(color: Int) = box.setTextColor(color)

    fun textFormatter(format: (String, Int) -> String) = box.setFormatter { text, first -> format(text, first) }

    fun cursorToEnd() = box.moveCursorToEnd()

    /^* The screen may have moved the widget since the last time. ^/
    private fun follow() {
        box.x = x
        box.y = y
        box.width = width
        box.height = height
        box.isVisible = visible
    }

    override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        follow()
        box.render(mouseX, mouseY, partialTick)
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        follow()
        return visible && box.mouseClicked(mouseX, mouseY, button)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean = box.keyPressed(keyCode, scanCode, modifiers)

    override fun charTyped(char: Char, modifiers: Int): Boolean = box.charTyped(char, modifiers)

    override fun focusChanged(focused: Boolean) = box.setFocus(focused)

    override fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput) = Unit
}
*///?}
