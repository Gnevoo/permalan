// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import net.minecraft.client.Minecraft;

import java.util.List;

/** Hopline's RowList: a centered list with the scrollbar right of the rows. */
public abstract class RowList<E extends ContainerObjectSelectionList.Entry<E>> extends ContainerObjectSelectionList<E> {
    protected RowList(Minecraft minecraft, int width, int height, int y, int itemHeight) {
        super(minecraft, width, height, y, y + height, itemHeight);
    }

    @Override
    public abstract int getRowWidth();

    @Override
    protected int getScrollbarPosition() {
        return width / 2 + getRowWidth() / 2 + 6;
    }

    /** Removes every current entry and adds these in order. */
    public void replaceEntries(List<? extends E> entries) {
        clearEntries();
        for (E entry : entries) addEntry(entry);
    }
}
