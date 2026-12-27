// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import dev.hopline.compat.legacy.GuiGraphics;
import net.minecraft.util.text.ITextComponent;

/** Hopline's darkened screen, with the widgets and lists of this package. */
public abstract class HoplineScreen extends ModernScreen {
    // Hopline's own values: written here, or Kotlin would not take them as constants
    public static final int TEXT = 0xFFFFFFFF;
    public static final int MUTED = 0xFFA0A0A0;
    public static final int GOOD = 0xFF55DD55;
    public static final int AMBER = 0xFFFFCC44;
    public static final int ERROR = 0xFFFF5555;

    protected HoplineScreen(ITextComponent title) {
        super(title);
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics) {
        super.renderBackground(guiGraphics);
        guiGraphics.fill(0, 0, width, height, 0x88000000);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(guiGraphics);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }
}
