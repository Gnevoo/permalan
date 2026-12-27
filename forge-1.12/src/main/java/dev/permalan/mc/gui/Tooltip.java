// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc.gui;

import net.minecraft.util.text.ITextComponent;

/** Hover text of a widget; HoverTexts draws it. */
public final class Tooltip {
    public final ITextComponent text;

    private Tooltip(ITextComponent text) {
        this.text = text;
    }

    public static Tooltip create(ITextComponent text) {
        return new Tooltip(text);
    }
}
