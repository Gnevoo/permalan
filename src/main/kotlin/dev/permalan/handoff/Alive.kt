package dev.permalan.handoff

import dev.permalan.link.Link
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
        if (thread != null) return
        thread = Thread({
            while (thread === Thread.currentThread()) {
                // The next host's copy is up to date: the game could go on there right now.
                val message = LinkMessages.frame(LinkMessages.ALIVE, byteArrayOf(if (HandoffHost.ready) 1 else 0))
                for (g in guests) runCatching { Link.toGuest(g, message) }
                Thread.sleep(PERIOD_MILLIS)
            }
        }, "PermaLAN-Alive").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.also { it.start() }
    }

    fun stop() {
        thread = null
        guests = emptyList()
    }
}
