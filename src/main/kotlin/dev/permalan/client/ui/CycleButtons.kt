// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.compat.cycleBuilder
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.network.chat.Component

/**
 * A button that goes through [values] and starts at [initial]. Before 1.21.11 the game looks up where [initial] is in
 * the list at the moment it is told, so it has to be told after the list: otherwise the first press starts from the
 * first value, and on a button that says "No" it seems to do nothing.
 */
internal fun <T : Any> cycleOf(values: List<T>, initial: T, label: (T) -> Component): CycleButton.Builder<T> {
    val builder = cycleBuilder(label, initial).withValues(values)
    //? if <1.21.11
    builder.withInitialValue(initial)
    return builder
}
