// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.util.text.ITextComponent;

/** A button that knows what it does, with the builder it has from Minecraft 1.19.3 on. */
public final class Button extends AbstractButton {
    /** For Kotlin's lambdas and Java's. */
    public interface Press {
        void onPress(Button button);
    }

    private final Press press;

    private Button(Builder builder) {
        super(builder.x, builder.y, builder.width, builder.height, builder.label);
        press = builder.press;
        hoverText = builder.hover;
    }

    @Override
    public void onPress() {
        press.onPress(this);
    }

    /** Only vanilla's screens call this, after drawing everything; HoverTexts does it for ours. */
    @Override
    public void drawButtonForegroundLayer(int mouseX, int mouseY) {
        if (hoverText == null || !isMouseOver(mouseX, mouseY)) return;
        new dev.hopline.compat.legacy.GuiGraphics().renderTooltip(Minecraft.getMinecraft().fontRenderer, hoverText.text, mouseX, mouseY);
    }

    public static Builder builder(ITextComponent label, Press press) {
        return new Builder(label, press);
    }

    public static final class Builder {
        private final ITextComponent label;
        private final Press press;
        private int x;
        private int y;
        private int width = 150;
        private int height = 20;
        private Tooltip hover;

        private Builder(ITextComponent label, Press press) {
            this.label = label;
            this.press = press;
        }

        public Builder bounds(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            return this;
        }

        public Builder tooltip(Tooltip tooltip) {
            hover = tooltip;
            return this;
        }

        public Button build() {
            return new Button(this);
        }
    }
}
