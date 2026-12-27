// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import dev.hopline.compat.legacy.GuiGraphics;
import dev.hopline.mc.FormattedCharSequence;
import dev.hopline.mc.FormattedTextField;
import kotlin.jvm.functions.Function2;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.util.text.ITextComponent;

import java.util.function.Consumer;

/** A text box with the modern methods, around 1.12.2's. */
public class EditBox extends AbstractWidget {
    private final GuiTextField input;
    private Consumer<String> responder;
    /** Grey text while the box is empty and not being typed in, or null. */
    public ITextComponent hint;

    public EditBox(FontRenderer font, int x, int y, int width, int height, ITextComponent message) {
        super(x, y, width, height, message);
        input = new GuiTextField(id, font, x, y, width, height);
    }

    /** The box may have been moved since. */
    private GuiTextField input() {
        input.x = x;
        input.y = y;
        input.width = width;
        input.height = height;
        input.setEnabled(enabled);
        return input;
    }

    public String getValue() {
        return input.getText();
    }

    public void setValue(String value) {
        String before = input.getText();
        input.setText(value);
        changedFrom(before);
    }

    private void changedFrom(String before) {
        if (responder != null && !input.getText().equals(before)) responder.accept(input.getText());
    }

    public void setMaxLength(int length) {
        input.setMaxStringLength(length);
    }

    public void setResponder(Consumer<String> responder) {
        this.responder = responder;
    }

    public void setEditable(boolean editable) {
        enabled = editable;
    }

    public void setFormatter(Function2<? super String, ? super Integer, FormattedCharSequence> formatter) {
        ((FormattedTextField) input).hopline$setFormatter(formatter);
    }

    public void moveCursorToEnd() {
        input.setCursorPositionEnd();
    }

    public void setHighlightPos(int position) {
        input.setSelectionPos(position);
    }

    public void tick() {
        input.updateCursorCounter();
    }

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        input.setFocused(focused);
    }

    @Override
    public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        input().drawTextBox();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        setFocused(true);
        input().mouseClicked((int) mouseX, (int) mouseY, button);
        return true;
    }

    @Override
    public boolean typed(char character, int lwjglKey) {
        if (!isFocused() || !enabled) return false;
        String before = input.getText();
        boolean used = input().textboxKeyTyped(character, lwjglKey);
        changedFrom(before);
        return used;
    }
}
