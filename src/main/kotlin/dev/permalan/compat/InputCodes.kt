// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

/**
 * The mouse button and key codes the screens look at. Minecraft 26.3 moved from GLFW to SDL and changed the
 * numbers (left button 0 to 1, Enter 257 to 40), so where the game has names for them they come from there.
 */
internal object InputCodes {
    //? if >=1.21.9 {
    /*const val LEFT_BUTTON: Int = com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
    private const val ENTER = com.mojang.blaze3d.platform.InputConstants.KEY_RETURN
    private const val KEYPAD_ENTER = com.mojang.blaze3d.platform.InputConstants.KEY_NUMPADENTER
    *///?} else {
    const val LEFT_BUTTON: Int = 0
    private const val ENTER = 257
    private const val KEYPAD_ENTER = 335
    //?}

    fun isEnter(key: Int): Boolean = key == ENTER || key == KEYPAD_ENTER
}
