// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import dev.hopline.client.HoplineClient
import dev.permalan.mixin.DisconnectedScreenAccessor
import net.minecraft.client.gui.GuiDisconnected
import net.minecraft.client.gui.GuiScreen

/** What the game itself says when the host is gone: plain text before 1.12, and a translated one from then on. */
private val LOST = mapOf(
    "Disconnected" to "multiplayer.disconnect.generic",
    "Server closed" to "multiplayer.disconnect.server_shutdown",
)

/** Why the connection ended. Without this a host that leaves looks like one that throws the player out. */
fun disconnectReasonKey(screen: GuiScreen?): String? = HoplineClient.lastDisconnectReasonKey
    ?: (screen as? GuiDisconnected)?.let { LOST[(it as DisconnectedScreenAccessor).`permalan$reason`()?.unformattedText] }
