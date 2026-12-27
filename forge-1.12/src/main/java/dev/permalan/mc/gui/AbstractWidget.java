// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import dev.hopline.compat.legacy.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.util.text.ITextComponent;

import java.util.concurrent.atomic.AtomicInteger;

/** A modern widget. It is a button for 1.12.2, so that vanilla's screens can have it too. */
public abstract class AbstractWidget extends GuiButton implements GuiEventListener {
    // Vanilla's screens tell buttons apart by a number; ours press themselves, but other mods may look at it
    private static final AtomicInteger IDS = new AtomicInteger(0x504C0000);

    private ITextComponent message;
    private boolean focused;
    /** Hover text, or null. */
    public Tooltip hoverText;

    protected AbstractWidget(int x, int y, int width, int height, ITextComponent message) {
        super(IDS.incrementAndGet(), x, y, width, height, message.getFormattedText());
        this.message = message;
    }

    public ITextComponent getMessage() {
        return message;
    }

    public void setMessage(ITextComponent message) {
        this.message = message;
        this.displayString = message.getFormattedText();
    }

    public boolean getActive() {
        return enabled;
    }

    public void setActive(boolean active) {
        enabled = active;
    }

    public boolean isFocused() {
        return focused;
    }

    public void setFocused(boolean focused) {
        this.focused = focused;
    }

    public boolean isHovered() {
        return hovered || focused;
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return visible && mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    /** The highlight of a widget reached with the keyboard is the same as under the mouse. */
    @Override
    protected int getHoverState(boolean mouseOver) {
        return super.getHoverState(mouseOver || focused);
    }

    @Override
    public final void drawButton(Minecraft mc, int mouseX, int mouseY, float partialTicks) {
        if (!visible) return;
        hovered = isMouseOver(mouseX, mouseY);
        renderWidget(new GuiGraphics(), mouseX, mouseY, partialTicks);
    }

    public final void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        drawButton(Minecraft.getMinecraft(), mouseX, mouseY, partialTick);
    }

    public int getHeight() {
        return height;
    }

    /** Vanilla's look unless it is overridden. */
    public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.drawButton(Minecraft.getMinecraft(), mouseX, mouseY, partialTick);
    }
}
