// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import dev.hopline.compat.legacy.GuiGraphics;
import dev.permalan.compat.legacy.HoverTexts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.text.ITextComponent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The methods a screen has on modern versions, on top of 1.12.2's. */
public abstract class ModernScreen extends GuiScreen {
    private final ITextComponent title;
    /** Everything that takes the mouse; the widgets among them are in vanilla's button list too, which is what gets drawn. */
    private final List<GuiEventListener> children = new ArrayList<>();
    private GuiEventListener focused;
    private boolean dragging;
    private double lastX;
    private double lastY;

    protected ModernScreen(ITextComponent title) {
        this.title = title;
    }

    public ITextComponent getTitle() {
        return title;
    }

    protected FontRenderer getFont() {
        return Minecraft.getMinecraft().fontRenderer;
    }

    protected Minecraft getMinecraft() {
        return Minecraft.getMinecraft();
    }

    public List<GuiEventListener> children() {
        return children;
    }

    // --- what the screens override

    protected void init() {}

    public void tick() {}

    public void removed() {}

    public void onClose() {
        mc.displayGuiScreen(null);
    }

    public boolean shouldCloseOnEsc() {
        return true;
    }

    public void renderBackground(GuiGraphics guiGraphics) {
        drawDefaultBackground();
    }

    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        for (GuiEventListener child : new ArrayList<>(children)) {
            if (child instanceof ContainerObjectSelectionList) {
                ((ContainerObjectSelectionList<?>) child).render(guiGraphics, mouseX, mouseY, partialTick);
            }
        }
        for (GuiButton button : new ArrayList<>(buttonList)) button.drawButton(mc, mouseX, mouseY, partialTick);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        for (EditBox box : boxes()) if (!box.isMouseOver(mouseX, mouseY)) box.setFocused(false);
        // A press may build the widgets again: only the first one hit gets it
        for (GuiEventListener child : new ArrayList<>(children)) {
            if (!child.mouseClicked(mouseX, mouseY, button)) continue;
            if (children.contains(child)) {
                focused = child.clicked();
                dragging = button == 0;
            }
            return true;
        }
        // Buttons other mods add to every screen
        for (GuiButton other : new ArrayList<>(buttonList)) {
            if (button != 0 || other instanceof AbstractWidget || !other.mousePressed(mc, (int) mouseX, (int) mouseY)) continue;
            other.playPressSound(mc.getSoundHandler());
            return true;
        }
        return false;
    }

    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        dragging = false;
        for (GuiEventListener child : new ArrayList<>(children)) child.mouseReleased(mouseX, mouseY, button);
        return false;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!dragging) return false;
        for (GuiEventListener child : new ArrayList<>(children)) {
            if (child.mouseDragged(mouseX, mouseY, button, dragX, dragY)) return true;
        }
        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        for (GuiEventListener child : new ArrayList<>(children)) {
            if (child.isMouseOver(mouseX, mouseY) && child.mouseScrolled(mouseX, mouseY, delta)) return true;
        }
        return false;
    }

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && shouldCloseOnEsc()) {
            onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            focusNext(isShiftKeyDown() ? -1 : 1);
            return true;
        }
        return focused != null && focused.keyPressed(keyCode, scanCode, modifiers);
    }

    /** 1.12.2 never tells about files dropped on the window. */
    public void onFilesDrop(List<Path> paths) {}

    // --- widgets

    protected <T extends GuiButton> T addRenderableWidget(T widget) {
        return addButton(widget);
    }

    /** Without "@Override": the game has it from 1.10 on. */
    protected <T extends GuiButton> T addButton(T widget) {
        if (widget instanceof GuiEventListener) children.add((GuiEventListener) widget);
        buttonList.add(widget);
        return widget;
    }

    protected <T extends ContainerObjectSelectionList<?>> T addRenderableWidget(T list) {
        children.add(list);
        return list;
    }

    /** One that takes the mouse here and is drawn by the screen itself. */
    protected <T extends GuiEventListener> T addWidget(T widget) {
        children.add(widget);
        return widget;
    }

    protected void removeWidget(GuiEventListener widget) {
        if (focused == widget) focused = null;
        children.remove(widget);
        if (widget instanceof GuiButton) buttonList.remove(widget);
    }

    protected void clearWidgets() {
        children.clear();
        buttonList.clear();
        focused = null;
    }

    /** Builds the widgets again, as after a resize. */
    protected void rebuildWidgets() {
        clearWidgets();
        init();
    }

    public GuiEventListener getFocused() {
        return focused;
    }

    public void setFocused(GuiEventListener widget) {
        if (focused instanceof AbstractWidget) ((AbstractWidget) focused).setFocused(false);
        focused = widget;
        if (widget instanceof AbstractWidget) ((AbstractWidget) widget).setFocused(true);
    }

    protected void setInitialFocus(GuiEventListener widget) {
        setFocused(widget);
    }

    private void focusNext(int step) {
        List<GuiEventListener> all = new ArrayList<>();
        for (GuiEventListener child : children) {
            if (child instanceof ContainerObjectSelectionList) {
                for (ContainerObjectSelectionList.Entry<?> row : ((ContainerObjectSelectionList<?>) child).children()) all.addAll(row.children());
            } else {
                all.add(child);
            }
        }
        all.removeIf(widget -> !(widget instanceof AbstractWidget) || !((AbstractWidget) widget).visible || !((AbstractWidget) widget).enabled);
        if (all.isEmpty()) return;
        int now = all.indexOf(focused);
        setFocused(all.get(now < 0 ? (step > 0 ? 0 : all.size() - 1) : Math.floorMod(now + step, all.size())));
        for (GuiEventListener child : children) {
            if (child instanceof ContainerObjectSelectionList) ((ContainerObjectSelectionList<?>) child).show(focused);
        }
    }

    /** All text boxes, also those in the rows of a list. */
    private List<EditBox> boxes() {
        List<EditBox> all = new ArrayList<>();
        for (GuiEventListener child : children) {
            if (child instanceof EditBox) all.add((EditBox) child);
            if (!(child instanceof ContainerObjectSelectionList)) continue;
            for (ContainerObjectSelectionList.Entry<?> row : ((ContainerObjectSelectionList<?>) child).children()) {
                for (GuiEventListener widget : row.children()) if (widget instanceof EditBox) all.add((EditBox) widget);
            }
        }
        return all;
    }

    // --- 1.12.2's own methods

    @Override
    public final void initGui() {
        Keyboard.enableRepeatEvents(true);
        children.clear();
        focused = null;
        init();
    }

    @Override
    public final void updateScreen() {
        boxes().forEach(EditBox::tick);
        tick();
    }

    @Override
    public final void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
        removed();
    }

    @Override
    public final void drawScreen(int mouseX, int mouseY, float partialTicks) {
        render(new GuiGraphics(), mouseX, mouseY, partialTicks);
        HoverTexts.draw(this, mouseX, mouseY);
    }

    @Override
    protected final void mouseClicked(int mouseX, int mouseY, int button) {
        lastX = mouseX;
        lastY = mouseY;
        mouseClicked((double) mouseX, (double) mouseY, button);
    }

    @Override
    protected final void mouseReleased(int mouseX, int mouseY, int button) {
        mouseReleased((double) mouseX, (double) mouseY, button);
    }

    @Override
    protected final void mouseClickMove(int mouseX, int mouseY, int button, long time) {
        double dragX = mouseX - lastX;
        double dragY = mouseY - lastY;
        lastX = mouseX;
        lastY = mouseY;
        if (dragX != 0 || dragY != 0) mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public final void handleMouseInput() throws IOException {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel == 0 || mc.currentScreen != this) return;
        int x = Mouse.getEventX() * width / mc.displayWidth;
        int y = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        mouseScrolled(x, y, wheel > 0 ? 1.0 : -1.0);
    }

    @Override
    protected final void keyTyped(char typedChar, int keyCode) {
        if (keyPressed(GLFW.of(keyCode), keyCode, 0)) return;
        if (focused != null) focused.typed(typedChar, keyCode);
    }
}
