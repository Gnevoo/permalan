// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
@file:JvmName("Compat")

package dev.permalan.compat

import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/** Java-friendly entry point for PermaLAN's mixins: opens [screen] through Hopline's version-safe helper. */
fun showScreen(mc: Minecraft, screen: Screen?) {
    mc.show(screen)
}
