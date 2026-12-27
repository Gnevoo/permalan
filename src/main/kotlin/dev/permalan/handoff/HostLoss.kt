// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.MessageScreen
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
import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import dev.permalan.replica.ByteIn
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents

/**
 * The host's computer has lost its power, its network or the game, without a word. If the next one has a copy that is
 * up to date nobody leaves: all stay in the world they see, the next host makes sure that the other one is really gone,
 * takes the world over and goes on from the last [dev.permalan.replica.Msg.POINT], and the rest follow.
 *
 * Client thread, except where it says otherwise.
 */
object HostLoss {
    private const val SILENCE_MILLIS = 2_500L

    /** With the connection still open, the host may just be stuck for a moment: less than this is no reason to go on without it. */
    private const val SURE_MILLIS = 5_000L

    /** How long the lost host has to answer when asked in every other way. */
    const val ANSWER_MILLIS = 4_000L
    private const val LONGEST_MILLIS = 75_000L

    /** Any longer than this is not "in a moment". */
    private const val LONG_MILLIS = 12_000L
    private const val POLL_MILLIS = 1_000L

    /**
     * What the game says when a connection just ends. All else is something the host has decided. The last one is for
     * when it looks before the reason has been written down.
     */
    private val ACCIDENTS =
        setOf("disconnect.endOfStream", "disconnect.timeout", "disconnect.genericReason", "disconnect.lost", "multiplayer.disconnect.generic")

    private class Loss(val active: ActiveJoin.Session, val broken: Boolean, var here: Boolean) {
        val host: String = PeerReporter.status?.host ?: active.worldName
        val since = System.nanoTime()

        @Volatile var over = false

        /** When somebody was last seen opening the world, or when the host was lost. */
        @Volatile var hopeAt = since
        var told = false
        val elapsed: Long get() = (System.nanoTime() - since) / 1_000_000
        val hopeless: Boolean get() = (System.nanoTime() - hopeAt) / 1_000_000 > LONGEST_MILLIS
    }

    private var lost: Loss? = null
    private var world: ClientLevel? = null

    /** On the way to whoever has the world now. */
    private var following = false

    /** The connection of the world the player sees has ended. */
    @JvmStatic
    @Volatile
    var isCutOff = false
        private set

    @Volatile
    private var heardAt = 0L
    private var ready = false
    private var tickedAt = 0L

    fun register() {
        LinkRouter.onHost(LinkMessages.ALIVE) { body ->
            heardAt = System.nanoTime()
            val input = ByteIn(body)
            val was = ready
            ready = input.u8() == 1
            // The old host goes on saying this for as long as its world stays on the screen.
            val host = input.utf()
            if (!FastRejoin.moving) ActiveJoin.hostIs(host)
            if (ready != was) PermaLan.LOG.info("Handoff: the game could {} go on without this host", if (ready) "now" else "no longer")
            lost?.let { if (!isCutOff) back(it) }
        }
    }

    private fun back(l: Loss) {
        if (!HandoffSuccessor.hostIsBack()) return // the world is not the host's any more
        PermaLan.LOG.info("Handoff: the host is back after {} ms", l.elapsed)
        l.over = true
        lost = null
        Between.end()
    }

    /** Client thread: waiting for somebody to go on with the world. This always comes to an end by itself. */
    val isWaiting: Boolean get() = lost != null

    /** Any thread: it has been quiet for too long, or the connection has ended. */
    val isSure: Boolean get() = isCutOff || (System.nanoTime() - heardAt) / 1_000_000 > SURE_MILLIS

    fun tick(mc: Minecraft) {
        val now = System.nanoTime()
        // This game stood still itself, and with it what the host has said meanwhile.
        if (heardAt != 0L && now - tickedAt > 500_000_000L) heardAt += now - tickedAt
        tickedAt = now
        if (mc.level !== world) {
            world = mc.level
            lost?.over = true
            lost = null
            following = false
            // Unless it was the connection to this one: then the host has gone at the very moment this player came in.
            isCutOff = isCutOff && world != null && mc.connection?.connection?.isConnected == false
            heardAt = 0L
            ready = false
        }
        if (mc.level == null || mc.isLocalServer || Seamless.isOn) return
        val l = lost
        if (l != null) {
            if (l.here && !HandoffSuccessor.takingOver) {
                l.here = false
                follow(l)
            }
            if (!l.told && l.elapsed > LONG_MILLIS) {
                l.told = true
                Between.begin(Component.translatable("permalan.handoff.lost_long", l.host))
            }
            if (l.hopeless && !l.here) giveUp(mc)
            return
        }
        if (FastRejoin.moving || HandoffSuccessor.undecided) return
        if (isCutOff || following) return giveUp(mc)
        if (ready && heardAt != 0L && (now - heardAt) / 1_000_000 > SILENCE_MILLIS) begin(broken = false)
    }

    /** The connection to the host has ended. True to stay in its world. */
    @JvmStatic
    fun stays(reason: Component): Boolean {
        val mc = Minecraft.getInstance()
        if (mc.level == null || mc.isLocalServer || Seamless.isOn) return false
        val stays = lost != null || FastRejoin.moving || HandoffSuccessor.undecided ||
            ready && (reason.contents as? TranslatableContents)?.key in ACCIDENTS && begin(broken = true)
        if (stays) {
            PermaLan.LOG.info("Handoff: the connection to the host has ended ({})", reason.string)
            isCutOff = true
            lost?.let(::cutOff)
        }
        return stays
    }

    private fun cutOff(l: Loss) {
        if (!HandoffSuccessor.cutOff(l.active.hostId!!) || l.here) return
        // The host had answered, and [watch] was waiting for it to say so here too.
        l.over = true
        lost = Loss(l.active, broken = true, here = true)
    }

    private fun begin(broken: Boolean): Boolean {
        val active = ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST && it.hostId != null } ?: return false
        val here = HandoffSuccessor.hostLost(active.hostId!!, broken)
        PermaLan.LOG.warn(
            "Handoff: the host is gone ({}), {}", if (broken) "the connection has ended" else "no sign of life",
            if (here) "the world goes on here" else "waiting for the next one",
        )
        val l = Loss(active, broken, here)
        lost = l
        Between.begin(Component.translatable("permalan.handoff.lost", l.host))
        if (!here) follow(l)
        return true
    }

    private fun follow(l: Loss) = Thread({
        try {
            watch(l)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Handoff: cannot find out who has the world", e)
            onClient(l) { giveUp(it) }
        }
    }, "PermaLAN-HostLoss").apply { isDaemon = true }.start()

    /** On its own thread: waits for the world to appear somewhere else. */
    private fun watch(l: Loss) {
        val mc = Minecraft.getInstance()
        val account = PermaLanClient.store.account(l.active.accountId) ?: throw IllegalStateException("no account for this world")
        val self = Holder(mc.user.profileId.toString(), l.active.selfName)
        val manager = LeaseManager(Backends.forWorld(account, l.active.cloudId), "worlds/${l.active.cloudId}/lease.json", self)
        while (!l.over) {
            val status = try {
                manager.status()
            } catch (e: Exception) {
                PermaLan.LOG.warn("Handoff: lease not reachable: {}", e.message)
                null
            }
            val lease = status?.let(::leaseOf)
            val holder = lease?.holder
            when {
                lease == null || holder == null -> Unit
                lease.state == LeaseState.IDLE -> return onClient(l) { giveUp(it) }
                // Whoever was going on with it has gone as well.
                status is LeaseStatus.Expired && holder.id != l.active.hostId -> return onClient(l) { giveUp(it) }
                // The next one has the world and needs a while to open it, in a big modpack more than a minute.
                lease.state == LeaseState.STARTING && status is LeaseStatus.Alive && holder.id != l.active.hostId && holder.id != self.id ->
                    l.hopeAt = System.nanoTime()
                lease.state != LeaseState.HOSTING -> Unit
                holder.id != l.active.hostId -> return onClient(l) { goTo(l, NextHost(holder, lease.transports)) }
                // Perhaps it was only this player's own connection.
                l.elapsed > (if (l.broken) ANSWER_MILLIS else 2 * ANSWER_MILLIS) && answers(l.active, lease.transports) { l.over } ->
                    return onClient(l) { goTo(l, NextHost(holder, lease.transports)) }
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun goTo(l: Loss, next: NextHost) {
        PermaLan.LOG.info("Handoff: the world is with {} after {} ms", next.holder.name, l.elapsed)
        l.over = true
        lost = null
        following = true
        FastRejoin.follow(next, l.active)
    }

    private fun onClient(l: Loss, action: (Minecraft) -> Unit) {
        val mc = Minecraft.getInstance()
        mc.execute { if (!l.over && lost === l) action(mc) }
    }

    /** Nobody could go on with it here: as when a host leaves without a next one. */
    private fun giveUp(mc: Minecraft) {
        val active = ActiveJoin.current()
        lost?.over = true
        lost = null
        following = false
        isCutOff = false
        FastRejoin.cancel()
        Between.leaving(mc)
        ActiveJoin.markPrompting()
        JoinFlow.closeActiveP2p()
        dev.permalan.compat.KeptJei.leaving()
        mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.title_lost")))
        if (active != null) mc.show(HandoffScreen(active, resume = true))
    }

    fun leaseOf(status: LeaseStatus): Lease? = when (status) {
        is LeaseStatus.Absent -> null
        is LeaseStatus.Alive -> status.lease
        is LeaseStatus.Expired -> status.lease
        is LeaseStatus.Handoff -> status.lease
        is LeaseStatus.Idle -> status.lease
    }

    /** Any thread: whether the host at [transports] still answers, asked in all ways at once. */
    fun answers(active: ActiveJoin.Session, transports: List<Transport>, cancelled: () -> Boolean): Boolean {
        val until = System.nanoTime() + ANSWER_MILLIS * 1_000_000
        val account = PermaLanClient.store.account(active.accountId) ?: return false
        val answer = CompletableFuture.supplyAsync({
            var there = false
            // A computer that has too much to do accepts a connection and says nothing, and a moment later it is back.
            while (!there && !cancelled() && System.nanoTime() < until) {
                val route = TransportConnector.connect(
                    transports = JoinPlanner.supported(transports),
                    store = StorageSignalStore(Backends.forWorld(account, active.cloudId)),
                    roomId = active.cloudId,
                    peerName = active.selfName,
                    isCancelled = { cancelled() || System.nanoTime() > until },
                )
                there = try {
                    route != null && StatusPing.answers(route.host, route.port)
                } finally {
                    route?.close()
                }
                if (!there) Thread.sleep(100)
            }
            there
        }) { Thread(it, "PermaLAN-HostCheck").apply { isDaemon = true }.start() }
        return try {
            answer.get(ANSWER_MILLIS, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            false
        }
    }
}
