// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.hopline.compat.legacy.Button
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.network.chat.Component

// Only compiled before Minecraft 1.19.4, whose widgets have tooltips of their own (see the build scripts).

/** Hover text of a widget; [HoverTexts] draws it. */
class Tooltip private constructor(val text: Component) {
    companion object {
        fun create(text: Component): Tooltip = Tooltip(text)
    }
}

fun AbstractWidget.setTooltip(tooltip: Tooltip?) = HoverTexts.setTooltip(this, tooltip?.text)

fun Button.Builder.tooltip(tooltip: Tooltip): Button.Builder =
    tooltip(dev.hopline.compat.legacy.Tooltip.create(tooltip.text))
