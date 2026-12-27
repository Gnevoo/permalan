// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.util.text.ITextComponent;

/** A widget that does something when it is pressed. Works in vanilla's screens as well. */
public abstract class AbstractButton extends AbstractWidget {
    protected AbstractButton(int x, int y, int width, int height, ITextComponent message) {
        super(x, y, width, height, message);
    }

    public abstract void onPress();

    /** The one call a vanilla screen makes for a click that hit the button, whatever screen it is. */
    @Override
    public void playPressSound(SoundHandler soundHandler) {
        super.playPressSound(soundHandler);
        onPress();
    }

    private boolean press() {
        playPressSound(Minecraft.getMinecraft().getSoundHandler());
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return button == 0 && enabled && isMouseOver(mouseX, mouseY) && press();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean press = keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE;
        return press && enabled && visible && press();
    }
}
