// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.compat.chatMessage
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.hopline.compat.showTextHover
import dev.permalan.compat.runCommandClick
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import java.lang.ref.WeakReference

/** Tells the player, on entering a world of this computer that is not permanent, how to make it permanent. */
object EnableNotice {
    private const val COMMAND = "/permalan enable"

    /** The world already looked at, so each visit gets one notice at most. */
    private var seen: WeakReference<IntegratedServer>? = null

    private var closeChat = false

    fun onClientTick(mc: Minecraft) {
        if (closeChat) {
            closeChat = false
            if (mc.currentScreen is ChatScreen) mc.show(null)
        }
        val server = mc.singleplayerServer ?: return
        // Without a screen in front: the chat fades while the world is still loading behind one.
        if (seen?.get() === server || mc.player == null || mc.level == null || mc.currentScreen != null) return
        seen = WeakReference(server)
        if (!PermaLanClient.isPermanentWorld(server)) mc.chatMessage(text())
    }

    /** A click on a message leaves the chat open, and what opens after it would wait until the player closes it. */
    fun closeChatNextTick() {
        closeChat = true
    }

    private fun text(): Component {
        val link = Component.translatable("permalan.notice.link").withStyle { style ->
            style
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(runCommandClick(COMMAND))
                .withHoverEvent(showTextHover(Component.translatable("permalan.notice.hover")))
        }
        return Component.translatable("permalan.notice.not_permanent", COMMAND, link)
    }
}
