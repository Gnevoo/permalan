// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import dev.permalan.mc.gui.AbstractWidget

// The 1.12.2 version of src/main/kotlin/dev/permalan/compat/legacy/Tooltip.kt, on dev.permalan.mc.gui.

typealias Tooltip = dev.permalan.mc.gui.Tooltip

fun AbstractWidget.setTooltip(tooltip: Tooltip?) {
    hoverText = tooltip
}
