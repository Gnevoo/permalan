// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import dev.hopline.compat.legacy.GuiGraphics;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A list that scrolls and whose rows have widgets, with the measures it has on modern versions. */
public abstract class ContainerObjectSelectionList<E extends ContainerObjectSelectionList.Entry<E>> implements GuiEventListener {
    private static final int BACKGROUND = 0x60000000;
    private static final int LINE = 0xFF303030;
    private static final int BAR_WIDTH = 6;

    protected final Minecraft minecraft;
    protected final int width;
    protected final int height;
    protected final int y0;
    protected final int y1;
    protected final int itemHeight;
    private final List<E> rows = new ArrayList<>();
    private E selected;
    private E clicked;
    private double scroll;
    private boolean scrolling;

    protected ContainerObjectSelectionList(Minecraft minecraft, int width, int height, int y0, int y1, int itemHeight) {
        this.minecraft = minecraft;
        this.width = width;
        this.height = height;
        this.y0 = y0;
        this.y1 = y1;
        this.itemHeight = itemHeight;
    }

    public int getRowWidth() {
        return 220;
    }

    protected int getScrollbarPosition() {
        return width / 2 + 124;
    }

    public List<E> children() {
        return Collections.unmodifiableList(rows);
    }

    protected void clearEntries() {
        rows.clear();
        selected = null;
        clicked = null;
    }

    protected int addEntry(E entry) {
        rows.add(entry);
        return rows.size() - 1;
    }

    public E getSelected() {
        return selected;
    }

    public void setSelected(E entry) {
        selected = entry;
    }

    public int getRowLeft() {
        return width / 2 - getRowWidth() / 2 + 2;
    }

    protected int getRowTop(int index) {
        return y0 + 4 - (int) scroll + index * itemHeight;
    }

    public int getMaxScroll() {
        return Math.max(0, rows.size() * itemHeight - (y1 - y0 - 4));
    }

    public double getScrollAmount() {
        return scroll;
    }

    public void setScrollAmount(double amount) {
        scroll = Math.max(0, Math.min(amount, getMaxScroll()));
    }

    /** Scrolls until the row that has [widget] is in view. */
    void show(GuiEventListener widget) {
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).children().contains(widget)) continue;
            int above = getRowTop(i) - y0 - 4;
            int below = y1 - getRowTop(i) - itemHeight;
            if (above < 0) setScrollAmount(scroll + above);
            else if (below < 0) setScrollAmount(scroll - below);
        }
    }

    protected E getEntryAtPosition(double mouseX, double mouseY) {
        int left = width / 2 - getRowWidth() / 2;
        if (!isMouseOver(mouseX, mouseY) || mouseX >= getScrollbarPosition() || mouseX < left || mouseX > left + getRowWidth()) return null;
        int depth = (int) Math.floor(mouseY - y0) + (int) scroll - 4;
        int index = depth / itemHeight;
        return depth >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        setScrollAmount(scroll);
        guiGraphics.fill(0, y0, width, y1, BACKGROUND);
        guiGraphics.enableScissor(0, y0, width, y1);
        E hovered = getEntryAtPosition(mouseX, mouseY);
        for (int i = 0; i < rows.size(); i++) {
            int top = getRowTop(i);
            if (top + itemHeight < y0 || top > y1) continue;
            E row = rows.get(i);
            row.render(guiGraphics, i, top, getRowLeft(), getRowWidth(), itemHeight - 4, mouseX, mouseY, row == hovered, partialTick);
        }
        guiGraphics.disableScissor();
        guiGraphics.fill(0, y0 - 1, width, y0, LINE);
        guiGraphics.fill(0, y1, width, y1 + 1, LINE);
        int most = getMaxScroll();
        if (most == 0) return;
        int x = getScrollbarPosition();
        int size = barHeight();
        int top = y0 + (int) (scroll * (y1 - y0 - size) / most);
        guiGraphics.fill(x, y0, x + BAR_WIDTH, y1, 0xFF000000);
        guiGraphics.fill(x, top, x + BAR_WIDTH, top + size, 0xFF808080);
        guiGraphics.fill(x, top, x + BAR_WIDTH - 1, top + size - 1, 0xFFC0C0C0);
    }

    private int barHeight() {
        int view = y1 - y0;
        return Math.max(Math.min(32, view), Math.min(view - 8, view * view / Math.max(1, rows.size() * itemHeight)));
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return mouseY >= y0 && mouseY <= y1 && mouseX >= 0 && mouseX <= width;
    }

    @Override
    public GuiEventListener clicked() {
        return clicked == null ? this : clicked.clicked();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        scrolling = button == 0 && mouseX >= getScrollbarPosition() && mouseX < getScrollbarPosition() + BAR_WIDTH;
        clicked = null;
        if (!isMouseOver(mouseX, mouseY)) return false;
        E row = getEntryAtPosition(mouseX, mouseY);
        if (row == null || !row.mouseClicked(mouseX, mouseY, button)) return scrolling;
        clicked = row;
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        scrolling = false;
        return clicked != null && clicked.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (clicked != null && clicked.mouseDragged(mouseX, mouseY, button, dragX, dragY)) return true;
        if (button != 0 || !scrolling) return false;
        if (mouseY < y0) setScrollAmount(0);
        else if (mouseY > y1) setScrollAmount(getMaxScroll());
        else setScrollAmount(scroll + dragY * Math.max(1.0, (double) getMaxScroll() / Math.max(1, y1 - y0 - barHeight())));
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        E row = getEntryAtPosition(mouseX, mouseY);
        if (row != null && row.mouseScrolled(mouseX, mouseY, delta)) return true;
        if (!isMouseOver(mouseX, mouseY)) return false;
        setScrollAmount(scroll - delta * itemHeight / 2.0);
        return true;
    }

    public abstract static class Entry<E extends Entry<E>> implements GuiEventListener {
        private GuiEventListener clicked;

        public abstract List<? extends GuiEventListener> children();

        public abstract void render(GuiGraphics guiGraphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovering, float partialTick);

        /** What modern versions read aloud. */
        public abstract List<? extends GuiEventListener> narratables();

        @Override
        public GuiEventListener clicked() {
            return clicked == null ? this : clicked;
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            clicked = null;
            for (GuiEventListener child : new ArrayList<>(children())) {
                if (!child.mouseClicked(mouseX, mouseY, button)) continue;
                clicked = child;
                return true;
            }
            return false;
        }

        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            return clicked != null && clicked.mouseReleased(mouseX, mouseY, button);
        }

        @Override
        public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
            return clicked != null && clicked.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
            for (GuiEventListener child : new ArrayList<>(children())) {
                if (child.isMouseOver(mouseX, mouseY) && child.mouseScrolled(mouseX, mouseY, delta)) return true;
            }
            return false;
        }
    }
}
