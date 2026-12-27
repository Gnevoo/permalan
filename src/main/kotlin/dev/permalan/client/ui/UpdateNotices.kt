// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.update.UpdateChecker
import net.minecraft.network.chat.Component

/** Updates with a notice: PermaLAN first, Hopline second, then any other mod built on Hopline. */
internal fun orderedUpdateNotices(): List<UpdateChecker.Update> {
    val all = UpdateChecker.available()
    if (all.size <= 1) return all
    val order = listOf("permalan", "hopline")
    return all.sortedBy { update ->
        order.indexOf(update.modId).let { if (it >= 0) it else order.size }
    }
}

/** "Update available: PermaLAN 9.9.9 (you have 1.3.0)". */
internal fun updateNoticeText(update: UpdateChecker.Update): Component =
    Component.translatable("permalan.update.available", update.displayName, update.release.version, update.installed)

/** "+1 more": how many further notices exist when only one compact row fits. */
internal fun updateNoticeMoreText(extra: Int): Component =
    Component.translatable("permalan.update.more", extra)
