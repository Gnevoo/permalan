// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

/** What takes the mouse and the keyboard in a screen, with the methods it has on modern versions. */
public interface GuiEventListener {
    default boolean mouseClicked(double mouseX, double mouseY, int button) {
        return false;
    }

    default boolean mouseReleased(double mouseX, double mouseY, int button) {
        return false;
    }

    default boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return false;
    }

    default boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return false;
    }

    default boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return false;
    }

    /** A key as 1.12.2 reports it: the character and LWJGL's code together. */
    default boolean typed(char character, int lwjglKey) {
        return false;
    }

    default boolean isMouseOver(double mouseX, double mouseY) {
        return false;
    }

    /** What has the keyboard after a click that this one took. */
    default GuiEventListener clicked() {
        return this;
    }
}
