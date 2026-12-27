// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.permalan.client.Backups
import dev.permalan.client.BackupsButtonLayout
import dev.permalan.client.PermaLanClient
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * The buttons PermaLAN adds to vanilla's screens. They are made here and not in the mixins because a mixin that
 * mentions Hopline's own Button makes Forge 1.14 load it too early (see Hopline's DECISIONS.md).
 */
object MenuButtons {
    /** The world's status, in the pause menu. */
    @JvmStatic
    fun status(screen: Screen): AbstractWidget =
        Button.builder(Component.translatable("permalan.status.button")) { PermaLanClient.openMenu(screen) }
            .bounds(5, 5, 80, 20).build()

    /** "PermaLAN backups", in the list of worlds. */
    @JvmStatic
    fun backups(screen: Screen, box: BackupsButtonLayout.Box): AbstractWidget =
        Button.builder(Component.translatable("permalan.backups.open")) { Backups.open(screen) }
            .bounds(box.x, box.y, box.width, box.height).build()
}
