package dev.permalan.handoff

import dev.hopline.compat.currentScreen
import dev.hopline.compat.leaveWorld
import dev.hopline.compat.show
import dev.hopline.join.TransportConnector
import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.HandoffScreen
import dev.permalan.client.JoinFlow
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageSignalStore
import dev.permalan.join.JoinPlanner
import dev.permalan.lease.Transport
import dev.permalan.replica.ByteIn
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.network.chat.Component

/**
 * The other players' side: while still playing they open a way to the next host, and when the world moves there they
 * go in as soon as it answers.
 */
object FastRejoin {
    private const val PROBE_MILLIS = 250L
    private const val GIVE_UP_MILLIS = 60_000L
    private val DIRECT = TransportConnector.DIRECT_TRANSPORT_TYPES

    @Volatile
    private var move: Move? = null

    fun register() {
        LinkRouter.onHost(LinkMessages.NEXT) { body -> onNext(NextHost.decode(ByteIn(body))) }
        LinkRouter.onHost(LinkMessages.SWITCH) {
            if (!HandoffSuccessor.onSwitch()) move?.switched = true
        }
        LinkRouter.onHost(LinkMessages.CANCEL) {
            HandoffSuccessor.cancel()
            cancel()
        }
    }

    private fun onNext(next: NextHost) {
        val active = ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST } ?: return
        cancel()
        move = Move(next, active).also { it.openTunnel() }
    }

    fun cancel() {
        move?.close()
        move = null
    }

    /** Client thread, every tick. True when this has taken over the screen. */
    fun tick(mc: Minecraft): Boolean {
        val m = move ?: return false
        if (m.leftAt == 0L) {
            // Told so, or the old host went away after having named the next one.
            val lost = mc.level == null && mc.currentScreen is DisconnectedScreen
            if (!m.switched && !lost) {
                if (ActiveJoin.current() == null) cancel() // the player left
                return false
            }
            if (mc.level == null && !lost) { // by themselves, while the next host was opening the world
                cancel()
                return false
            }
            if (m.searchedSince == 0L) m.search(mc)
            // Otherwise the player stays in the old world until the new one answers.
            if (lost) {
                m.leave(mc, false)
            } else if (m.waited() > GIVE_UP_MILLIS) {
                cancel()
                Between.end()
            }
            return m.leftAt != 0L
        }
        if (Seamless.isOn) return false // still in the old world
        if (mc.level != null) {
            PermaLan.LOG.info("Handoff: playing again {} ms after leaving the previous host", m.elapsed())
            m.arrive()
            move = null
            return false
        }
        if (m.elapsed() > GIVE_UP_MILLIS) {
            PermaLan.LOG.warn("Handoff: {} did not answer, asking the cloud", m.next.holder.name)
            cancel()
            mc.show(HandoffScreen(m.active, resume = true))
            return true
        }
        if (m.connecting && mc.currentScreen is DisconnectedScreen) {
            // It answered and then refused, for example because it was still starting.
            m.connecting = false
            mc.show(FastRejoinScreen(m))
            m.search(mc)
            return true
        }
        return false
    }

    class Move(val next: NextHost, val active: ActiveJoin.Session) {
        @Volatile var switched = false
        @Volatile var connecting = false
        @Volatile var leftAt = 0L
        var searchedSince = 0L
            private set
        @Volatile
        private var closed = false

        @Volatile
        private var tunnel: TransportConnector.Route? = null

        /** The game goes through the tunnel, which is no longer ours to close. */
        @Volatile
        private var tunnelUsed = false

        fun elapsed() = (System.nanoTime() - leftAt) / 1_000_000

        fun waited() = (System.nanoTime() - searchedSince) / 1_000_000

        fun leave(mc: Minecraft, playing: Boolean) {
            leftAt = System.nanoTime()
            if (playing) {
                dev.permalan.compat.KeptJei.leaving()
                Between.leaving(mc)
                mc.leaveWorld(FastRejoinScreen(this))
            } else {
                Between.end()
                mc.show(FastRejoinScreen(this))
            }
        }

        fun openTunnel() = Thread({
            try {
                val account = PermaLanClient.store.account(active.accountId) ?: return@Thread
                val route = TransportConnector.connect(
                    transports = JoinPlanner.supported(next.transports).filter { it.type !in DIRECT },
                    store = StorageSignalStore(Backends.forWorld(account, active.cloudId)),
                    roomId = active.cloudId,
                    peerName = active.selfName,
                    isCancelled = { closed },
                    onPhase = {},
                    onP2pClient = {},
                )
                val late = synchronized(this) {
                    if (!closed) tunnel = route
                    closed
                }
                if (late) route?.close()
                PermaLan.LOG.info("Handoff: way to {} open via {}", next.holder.name, route?.via ?: "nothing but direct addresses")
            } catch (e: Exception) {
                PermaLan.LOG.warn("Handoff: no tunnel to {}: {}", next.holder.name, e.toString())
            }
        }, "PermaLAN-NextTunnel").apply { isDaemon = true }.start()

        /** Asks every address until the world answers, then connects. */
        fun search(mc: Minecraft) {
            searchedSince = System.nanoTime()
            Thread({ ask(mc) }, "PermaLAN-FastRejoin").apply { isDaemon = true }.start()
        }

        private fun ask(mc: Minecraft) {
            val direct = TransportConnector.allowed(next.transports).filter { it.type in DIRECT }
            while (!closed) {
                val round = System.nanoTime()
                val answers = direct.mapNotNull { address(it) }
                    .map { (host, port) -> CompletableFuture.supplyAsync { if (StatusPing.answers(host, port)) host to port else null } }
                val viaTunnel = tunnel
                val tunnelAnswers = viaTunnel?.let { CompletableFuture.supplyAsync { StatusPing.answers(it.host, it.port) } }
                val found = answers.firstNotNullOfOrNull { runCatching { it.get(1_500, TimeUnit.MILLISECONDS) }.getOrNull() }
                if (closed) return
                if (found != null) return connect(mc, found.first, found.second, null)
                if (viaTunnel != null && runCatching { tunnelAnswers!!.get(1_500, TimeUnit.MILLISECONDS) }.getOrNull() == true) {
                    return connect(mc, viaTunnel.host, viaTunnel.port, viaTunnel.closeable)
                }
                val rest = PROBE_MILLIS - (System.nanoTime() - round) / 1_000_000
                if (rest > 0) Thread.sleep(rest)
            }
        }

        private fun address(t: Transport) = TransportConnector.parseHostPort(t.addr, TransportConnector.DEFAULT_PORT)

        private fun connect(mc: Minecraft, host: String, port: Int, way: AutoCloseable?) {
            PermaLan.LOG.info("Handoff: {} answers after {} ms", next.holder.name, waited())
            mc.execute {
                if (closed) return@execute
                if (leftAt != 0L) return@execute enter(mc, host, port, way)
                if (Seamless.fits(mc)) {
                    leftAt = System.nanoTime()
                    Seamless.join(mc) { enter(mc, host, port, way) }
                    return@execute
                }
                Curtain.before(mc, Component.translatable("permalan.handoff.moving", next.holder.name)) {
                    if (closed) return@before
                    if (leftAt == 0L) leave(mc, mc.level != null)
                    enter(mc, host, port, way)
                }
            }
        }

        private fun enter(mc: Minecraft, host: String, port: Int, way: AutoCloseable?) {
            connecting = true
            if (way != null) {
                tunnelUsed = true
                dev.hopline.join.ActiveTunnel.set(way)
            } else {
                JoinFlow.closeActiveP2p()
            }
            JoinFlow.enterAsGuest(mc, null, host, port, active.worldName, active.cloudId, active.accountId, next.holder.id)
        }

        /** Playing: what is still open and not needed goes. */
        fun arrive() = close()

        @Synchronized
        fun close() {
            closed = true
            if (!tunnelUsed) tunnel?.close()
        }
    }
}
