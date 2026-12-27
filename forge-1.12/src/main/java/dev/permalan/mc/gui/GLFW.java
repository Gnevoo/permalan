// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import org.lwjgl.input.Keyboard;

/** The key codes modern versions use, for the keys our screens look at. */
public final class GLFW {
    public static final int GLFW_KEY_SPACE = 32;
    public static final int GLFW_KEY_1 = 49;
    public static final int GLFW_KEY_9 = 57;
    public static final int GLFW_KEY_ESCAPE = 256;
    public static final int GLFW_KEY_ENTER = 257;
    public static final int GLFW_KEY_TAB = 258;
    public static final int GLFW_KEY_RIGHT = 262;
    public static final int GLFW_KEY_LEFT = 263;
    public static final int GLFW_KEY_DOWN = 264;
    public static final int GLFW_KEY_UP = 265;
    public static final int GLFW_KEY_KP_ENTER = 335;

    private GLFW() {}

    /** The modern code of one of LWJGL 2's; -1 for the keys nobody asks for. */
    static int of(int key) {
        if (key >= Keyboard.KEY_1 && key <= Keyboard.KEY_9) return GLFW_KEY_1 + key - Keyboard.KEY_1;
        switch (key) {
            case Keyboard.KEY_SPACE: return GLFW_KEY_SPACE;
            case Keyboard.KEY_ESCAPE: return GLFW_KEY_ESCAPE;
            case Keyboard.KEY_RETURN: return GLFW_KEY_ENTER;
            case Keyboard.KEY_TAB: return GLFW_KEY_TAB;
            case Keyboard.KEY_RIGHT: return GLFW_KEY_RIGHT;
            case Keyboard.KEY_LEFT: return GLFW_KEY_LEFT;
            case Keyboard.KEY_DOWN: return GLFW_KEY_DOWN;
            case Keyboard.KEY_UP: return GLFW_KEY_UP;
            case Keyboard.KEY_NUMPADENTER: return GLFW_KEY_KP_ENTER;
            default: return -1;
        }
    }
}
