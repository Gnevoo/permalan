// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.client.HostController
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** Window title suffix showing the current host and next successor in permanent worlds. */
object HandoffTitle {
    @Volatile
    private var lastSuffix: String? = null

    @JvmStatic
    fun suffix(): String? {
        if (HostController.isSessionActive()) {
            val host = Minecraft.getInstance().user.name
            val next = SuccessorService.current?.name
            if (next != null && !HandoffHost.ready) return Component.translatable("permalan.title.host_next_preparing", host, next).string
            return format(host, next)
        }
        val guestStatus = PeerReporter.status ?: return null
        return format(guestStatus.host, guestStatus.next)
    }

    fun tick(mc: Minecraft) {
        val current = suffix()
        if (current != lastSuffix) {
            lastSuffix = current
            mc.updateTitle()
        }
    }

    private fun format(host: String, next: String?): String =
        if (next != null) {
            Component.translatable("permalan.title.host_next", host, next).string
        } else {
            Component.translatable("permalan.title.host", host).string
        }
}
