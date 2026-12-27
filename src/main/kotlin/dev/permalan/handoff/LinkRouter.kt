// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.link.Link
import net.minecraft.server.level.ServerPlayer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Dispatches `permalan:link` messages by their first byte (message type). */
object LinkRouter {
    private val installed = AtomicBoolean(false)
    private val guestHandlers = ConcurrentHashMap<Int, (ServerPlayer, ByteArray) -> Unit>()
    private val hostHandlers = ConcurrentHashMap<Int, (ByteArray) -> Unit>()

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        Link.fromGuest = Link.GuestHandler { player, data -> dispatchGuest(player, data) }
        Link.fromHost = Link.HostHandler { data -> dispatchHost(data) }
    }

    fun onGuest(type: Int, handler: (ServerPlayer, ByteArray) -> Unit) {
        guestHandlers[type and 0xFF] = handler
    }

    fun onHost(type: Int, handler: (ByteArray) -> Unit) {
        hostHandlers[type and 0xFF] = handler
    }

    private fun dispatchGuest(player: ServerPlayer, data: ByteArray) {
        if (data.isEmpty()) return
        val handler = guestHandlers[data[0].toInt() and 0xFF] ?: return
        handler(player, data.copyOfRange(1, data.size))
    }

    private fun dispatchHost(data: ByteArray) {
        if (data.isEmpty()) return
        val handler = hostHandlers[data[0].toInt() and 0xFF] ?: return
        handler(data.copyOfRange(1, data.size))
    }
}
