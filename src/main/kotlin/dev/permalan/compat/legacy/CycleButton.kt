// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

//? if <1.17 {
/*import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
//? if >=1.14 || <1.13
import net.minecraft.client.gui.components.AbstractButton as VanillaButton

// Minecraft 1.17 brought these classes.

/^* A button that goes through some values: back with Shift or the wheel. ^/
class CycleButton<T : Any> private constructor(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    private val name: Component,
    private val label: (T) -> Component,
    private val values: List<T>,
    initial: T,
    private val changed: (CycleButton<T>, T) -> Unit,
) : VanillaButton(x, y, width, height, /^? if >=1.16 || <1.13 {^/Component.empty()/^?} else {^//^""^//^?}^/) {
    var value: T = initial
        private set

    init {
        show()
    }

    private fun show() {
        // Vanilla's text for this, options.generic_value, is from 1.16 on.
        val text = Component.empty().append(name).append(": ").append(label(value))
        //? if >=1.16 || <1.13 {
        message = text
        //?} else
        /^message = text.coloredString^/
    }

    private fun move(step: Int) {
        value = values[Math.floorMod(values.indexOf(value) + step, values.size)]
        show()
        changed(this, value)
    }

    override fun onPress() = move(if (Screen.hasShiftDown()) -1 else 1)

    //? if >=1.14 || <1.13 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, delta: Double): Boolean {
        if (!active || !visible || delta == 0.0 || !isMouseOver(mouseX, mouseY)) return false
    //?} else {
    /^override fun mouseScrolled(delta: Double): Boolean {
        if (!active || !visible || delta == 0.0) return false // HoplineScreen asks the button under the mouse
    ^///?}
        move(if (delta > 0) -1 else 1)
        return true
    }

    class Builder<T : Any>(private val label: (T) -> Component, private var initial: T) {
        private var values: List<T> = listOf(initial)

        fun withValues(values: List<T>): Builder<T> = apply { this.values = values }

        fun withInitialValue(value: T): Builder<T> = apply { initial = value }

        fun create(x: Int, y: Int, width: Int, height: Int, name: Component, changed: (CycleButton<T>, T) -> Unit): CycleButton<T> =
            CycleButton(x, y, width, height, name, label, values, initial, changed)
    }
}

fun <T : Any> cycleBuilder(label: (T) -> Component, initial: T): CycleButton.Builder<T> = CycleButton.Builder(label, initial)

/^* Only the name: 1.16 reads the message of the focused widget aloud and nothing else. ^/
class NarrationElementOutput private constructor()

typealias NarratableEntry = GuiEventListener
*///?}
