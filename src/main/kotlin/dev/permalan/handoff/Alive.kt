// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.link.Link
import dev.permalan.replica.ByteOut
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.server.level.ServerPlayer

/**
 * Tells the guests twice a second that this host is still there: a computer that loses its power says nothing, and
 * the game itself takes half a minute to notice. On a thread of its own, as a server that is busy has not gone.
 */
object Alive {
    const val PERIOD_MILLIS = 500L

    @Volatile
    private var guests: List<ServerPlayer> = emptyList()

    @Volatile
    private var thread: Thread? = null

    /** Server thread, once a second. */
    fun update(server: IntegratedServer) {
        guests = server.playerList.players.filter { !dev.hopline.compat.isOwner(server, it) }
        if (thread?.isAlive == true) return
        val host = Minecraft.getInstance().user.profileId.toString()
        // Known before it starts, or it would find that it is not the one and end.
        val own = Thread({
            while (thread === Thread.currentThread()) {
                // The next host has what it needs: the game could go on there.
                val message = ByteOut().u8(LinkMessages.ALIVE).u8(if (HandoffHost.covered) 1 else 0).utf(host).toByteArray()
                for (g in guests) runCatching { Link.toGuest(g, message) }
                Thread.sleep(PERIOD_MILLIS)
            }
        }, "PermaLAN-Alive").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
        thread = own
        own.start()
    }

    fun stop() {
        thread = null
        guests = emptyList()
    }
}
