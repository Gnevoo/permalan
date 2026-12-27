// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.MessageScreen
import dev.hopline.compat.currentScreen
import dev.hopline.compat.isOwner
import dev.hopline.compat.leaveWorld
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.host.HostSession
import dev.permalan.lease.Transport
import dev.permalan.link.Link
import dev.permalan.mixin.MinecraftServerAccessor
import dev.permalan.replica.ByteIn
import dev.permalan.replica.ByteOut
import dev.permalan.replica.HostRecorder
import dev.permalan.replica.HostReplica
import dev.permalan.replica.LiveSaves
import dev.permalan.replica.MessageAssembler
import dev.permalan.replica.MessagePipe
import dev.permalan.replica.Msg
import dev.permalan.replica.unzipMessage
import dev.permalan.replica.zipMessage
import java.util.UUID
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.storage.LevelResource

/**
 * The host's side: keeps the chosen successor's copy of the world up to date while playing, and on leaving passes the
 * game to it. Anything that goes wrong ends in the ordinary exit, with the world saved to the cloud.
 */
object HandoffHost {
    private class Peer(val id: UUID, val name: String, val session: Int, @Volatile var player: ServerPlayer) {
        val since = System.currentTimeMillis()

        // Replica thread only.
        val pipe = MessagePipe({ Link.toGuest(player, LinkMessages.data(session, it)) })
        lateinit var assembler: MessageAssembler
        var replica: HostReplica? = null

        /** It has the base copy and gets every change. */
        @Volatile var live = false
        @Volatile var behind = Int.MAX_VALUE

        /** Per cent of the base copy. */
        @Volatile var downloaded = 0

        /** It has loaded the world's data ahead, or is too old to say. */
        @Volatile var loaded = true

        /** Until then what it gets waits there. In a big modpack that is minutes. */
        val opened: Boolean get() = behind != Int.MAX_VALUE

        /** It has everything up to some moment. */
        @Volatile var pointed = false
        var points = 0

        /** What has not left this computer yet. */
        @Volatile var queued = 0L
        @Volatile var pointGone = true
        var told = false

        private var tellAt = System.nanoTime() + 60_000_000_000L
        private var toldAt = 0L
        private var toldBytes = 0L
        private var toldPoints = 0
        private var toldCost = 0L

        /** Server thread. Now and then, what all this costs. */
        fun tell(s: LiveSaves) {
            val now = System.nanoTime()
            if (now < tellAt) return
            val points = s.points - toldPoints
            if (toldAt != 0L && points > 0) {
                val millis = (now - toldAt) / 1_000_000
                PermaLan.LOG.info(
                    "Handoff: {} gets {} KB/s, everything that belongs together each {} ms, which takes {} ms",
                    name, (pipe.sentBytes - toldBytes) * 1000 / 1024 / millis, millis / points, (s.cost - toldCost) / 100_000 / points / 10.0,
                )
            }
            tellAt = now + if (toldAt == 0L) 20_000_000_000L else 600_000_000_000L
            toldAt = now
            toldBytes = pipe.sentBytes
            toldPoints = s.points
            toldCost = s.cost
        }

        /** Where the others will find the world. Null until it is ready to take over. */
        @Volatile var next: NextHost? = null
        @Volatile var verified = false

        /** Why it cannot take over. */
        @Volatile var gone: String? = null
    }

    @Volatile
    private var recorder: HostRecorder? = null

    @Volatile
    private var peer: Peer? = null

    /** The cloud has a copy the recorder knows all later changes of. */
    @Volatile
    private var based = false

    @Volatile
    private var savedMark = 0L
    private var marks = 0L
    private var sessions = 0
    private var lastChoiceAt = 0L
    private var lastSyncRequest = 0L
    private var recorderRetryAt = 0L
    private val retryAt = HashMap<UUID, Long>()
    private val withoutDisk = HashSet<UUID>()

    @Volatile
    var leaving: Leaving? = null
        private set

    /** Whether the next host could take over right now. */
    val ready: Boolean get() = peer.let { it != null && it.live && it.gone == null && it.behind <= MAX_BEHIND }

    /**
     * If this computer vanished now, the next host would have what is needed to go on. When its copy is still opening, or
     * has a lot to catch up with, that takes a while, but all else would be an older world and take as long.
     */
    val covered: Boolean get() = peer.let { it != null && it.pointed && it.gone == null }

    /** True while changes are being recorded: the copy for the cloud must then be saved through [save]. */
    val recording: Boolean get() = recorder != null

    fun register() {
        LinkRouter.onGuest(LinkMessages.DATA) { player, body ->
            onPeer(player, body) { p -> p.assembler.onFragment(body.copyOfRange(1, body.size)) }
        }
        LinkRouter.onGuest(LinkMessages.ACK) { player, body ->
            onPeer(player, body) { p -> p.pipe.onAck(ByteIn(body).run { u8(); long8() }) }
        }
        LinkRouter.onGuest(LinkMessages.DOWNLOADED) { player, body ->
            val p = peer
            if (p != null && p.id == player.uuid && body.size >= 2 && body[0].toInt() and 0xFF == p.session) {
                p.downloaded = body[1].toInt().coerceIn(0, 100)
            }
        }
        LinkRouter.onGuest(LinkMessages.GIVE_UP) { player, body ->
            val p = peer
            if (p != null && p.id == player.uuid && body.isNotEmpty() && body[0].toInt() and 0xFF == p.session) {
                p.gone = ByteIn(body).run { u8(); utf() }
            }
        }
    }

    /** On the replica thread. What a guest sends must never stop the recorder. */
    private fun onPeer(player: ServerPlayer, body: ByteArray, action: (Peer) -> Unit) {
        val p = peer ?: return
        if (p.id != player.uuid || body.isEmpty() || body[0].toInt() and 0xFF != p.session) return
        recorder?.post {
            if (p.gone != null) return@post
            try {
                action(p)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Handoff: message of {} not understood", p.name, e)
                p.gone = "bad message"
            }
        }
    }

    // ---- while playing

    /** Server thread. This player failed a short while ago: another one may do better. */
    fun isResting(player: UUID): Boolean = (retryAt[player] ?: 0L) > System.currentTimeMillis()

    /** Server thread. Whether that is because its disk is full. */
    fun lacksDisk(player: UUID): Boolean = player in withoutDisk

    /** Server thread. How far the copy of [name], the next host, is, and the amount that goes with it. */
    fun progress(name: String): Pair<CopyStage, Int> {
        val p = peer?.takeIf { it.name == name && it.gone == null } ?: return CopyStage.WAITING to 0
        return when {
            !p.live -> CopyStage.DOWNLOADING to p.downloaded
            !p.opened -> CopyStage.OPENING to 0
            p.behind > MAX_BEHIND -> CopyStage.CATCHING_UP to p.behind
            !p.loaded -> CopyStage.SLOW to 0
            else -> CopyStage.READY to 0
        }
    }

    private var saves: LiveSaves? = null

    /** Server thread, every tick: keeps the copy so complete that the game can go on there at any moment. */
    @JvmStatic
    fun tick(server: IntegratedServer) {
        val r = recorder
        val p = peer
        if (r == null || p == null || !p.live || p.gone != null || leaving?.frozen == true) {
            if (saves != null) LiveSaves.watching = false
            saves = null
            return
        }
        val s = saves ?: LiveSaves(server, (server as MinecraftServerAccessor).storageSource.getLevelPath(LevelResource.ROOT), r).also { saves = it }
        LiveSaves.watching = true
        if (p.queued > MAX_QUEUED) return // a slow connection
        if (s.tick()) r.saved(anytime = true)
        val free = p.pointGone && p.queued < FEW_BYTES
        if (s.pointDue(free, !p.opened)) {
            if (free && p.points > 0) p.pointed = true // the one before has left this computer
            p.points++
            p.pointGone = false
            r.point(s.point(), s.stores)
            r.post {
                p.queued = p.pipe.queuedBytes
                p.pointGone = true
            }
        }
        p.tell(s)
    }

    /** Server thread, once a second while hosting, after [SuccessorService.serverTick]. */
    fun serverTick(server: IntegratedServer) {
        Alive.update(server)
        if (leaving != null) return
        val now = System.currentTimeMillis()
        val choice = SuccessorService.current
        val r = recorder
        r?.flush()
        peer?.let { p ->
            val online = server.playerList.getPlayer(p.id)
            when {
                online == null -> {
                    drop(p, "left the game")
                    // Perhaps this computer is the one without a connection, and the game goes on there.
                    HostController.checkLease()
                }
                p.gone != null -> {
                    if (p.gone != LinkMessages.HOST_IS_BACK) {
                        retryAt[p.id] = now + RETRY_MILLIS
                        if (p.gone == LinkMessages.NO_ROOM) withoutDisk.add(p.id) else withoutDisk.remove(p.id)
                        HandoffNews.failed(p.id, p.name, p.gone)
                    }
                    drop(p, p.gone!!)
                }
                choice?.name != p.name -> drop(p, if (HostController.fastHandoff) "another successor was chosen" else "this world does not want it any more")
                !p.opened && now - p.since > BASE_TIMEOUT_MILLIS -> {
                    retryAt[p.id] = now + RETRY_MILLIS
                    withoutDisk.remove(p.id)
                    HandoffNews.failed(p.id, p.name)
                    drop(p, "no copy of the world after ${BASE_TIMEOUT_MILLIS / 60_000} min")
                }
                else -> {
                    if (!p.told && p.live && p.behind <= MAX_BEHIND) {
                        p.told = true
                        HandoffNews.ready(p.id, p.name, SuccessorService.modsOf(p.id))
                    }
                    p.player = online
                    r?.post {
                        p.pipe.pump()
                        p.queued = p.pipe.queuedBytes
                    }
                }
            }
        }
        if (choice == null) {
            if (r != null && (!HostController.fastHandoff || now - lastChoiceAt > IDLE_MILLIS)) stopRecorder()
            return
        }
        lastChoiceAt = now
        if (r == null) {
            if (now >= recorderRetryAt) startRecorder(server)
            return
        }
        if (!based) {
            // The recording starts from a copy in the cloud made after it began.
            if (now - lastSyncRequest > SYNC_RETRY_MILLIS) {
                lastSyncRequest = now
                HostController.syncNowAsync()
            }
            return
        }
        if (peer == null) {
            val player = server.playerList.players.firstOrNull { it.gameProfile.name == choice.name } ?: return
            if (!isResting(player.uuid)) offer(r, player)
        }
    }

    private fun startRecorder(server: IntegratedServer) {
        val root = (server as MinecraftServerAccessor).storageSource.getLevelPath(LevelResource.ROOT)
        based = false
        savedMark = 0L
        lastSyncRequest = 0L
        recorder = HostRecorder(server, root, null).also { r ->
            r.failed = {
                peer?.gone = "the recording failed"
                server.execute {
                    if (recorder === r) {
                        recorderRetryAt = System.currentTimeMillis() + RETRY_MILLIS
                        stopRecorder()
                    }
                }
            }
        }
        PermaLan.LOG.info("Handoff: recording the world for the next host")
    }

    private fun stopRecorder() {
        peer?.let { drop(it, "the recording ended") }
        recorder?.close()
        recorder = null
        based = false
    }

    private fun offer(r: HostRecorder, player: ServerPlayer) {
        sessions = (sessions + 1) and 0xFF
        val p = Peer(player.uuid, player.gameProfile.name, sessions, player)
        val context = HostController.handoffContext() ?: return
        p.assembler = MessageAssembler({ onMessage(p, it) }, { Link.toGuest(p.player, LinkMessages.ack(p.session, it)) })
        peer = p
        r.attach({ p.pipe.send(it) }) { replica, head ->
            p.replica = replica
            if (p.gone != null) return@attach
            if (head == null) {
                p.gone = "nothing in the cloud to start from"
                return@attach
            }
            PermaLan.LOG.info("Handoff: {} gets a copy of the world", p.name)
            val offer = Offer(p.session, context.cloudId, head, context.worldName)
            if (!Link.toGuest(p.player, LinkMessages.frame(LinkMessages.OFFER, offer.encode()))) p.gone = "no link"
        }
    }

    private fun drop(p: Peer, reason: String) {
        PermaLan.LOG.info("Handoff: {} no longer keeps a copy of the world: {}", p.name, reason)
        if (peer === p) peer = null
        p.gone = p.gone ?: reason
        Link.toGuest(p.player, LinkMessages.frame(LinkMessages.CANCEL, byteArrayOf()))
        recorder?.detach()
    }

    /** Replica thread. */
    private fun onMessage(p: Peer, message: ByteArray) {
        val input = ByteIn(unzipMessage(message))
        when (val type = input.u8()) {
            Msg.BASE_READY -> {
                if (p.replica?.baseReady(input.utf()) == true) {
                    p.live = true
                    PermaLan.LOG.info("Handoff: {} has the base copy, sending changes ({} KB queued)", p.name, p.pipe.queuedBytes / 1024)
                } else {
                    p.gone = "its base copy is too old"
                }
            }
            Msg.PROGRESS -> {
                p.behind = input.varInt()
                if (input.remaining > 0) p.loaded = input.u8() != 0
            }
            Msg.READY -> p.next = NextHost.decode(input)
            Msg.VERIFIED -> p.verified = true
            Msg.FAILED -> p.gone = input.utf()
            else -> if (p.replica?.onMessage(type, input) != true) PermaLan.LOG.debug("Handoff: unknown message {}", type)
        }
    }

    // ---- hooks of the hosting session

    /**
     * Server thread: [save] writes the world for the next copy in the cloud. That copy matters more than the one for the
     * next host: whatever goes wrong here with the second one must not keep the first from being made.
     */
    fun save(save: () -> Unit) {
        val r = recorder
        if (r == null || leaving?.frozen == true) return save()
        val id = ++marks
        var saved = false
        var ofTheSave: Throwable? = null
        try {
            r.mark(id) {
                saved = true
                try {
                    save()
                } catch (t: Throwable) {
                    ofTheSave = t
                    throw t
                }
            }
            savedMark = id
        } catch (e: Exception) {
            if (ofTheSave != null) throw e
            PermaLan.LOG.error("Handoff: the recording failed while the world was being saved", e)
            r.failed?.invoke()
            if (!saved) save()
        }
    }

    /** Server thread, after any save. */
    fun saved() {
        if (leaving?.frozen != true) recorder?.saved()
    }

    /** The copy made with the last [save] is in the cloud. */
    fun committed(head: String?) {
        val r = recorder ?: return
        val id = savedMark
        if (id == 0L || head == null) return
        r.committed(id, head)
        based = true
    }

    /** Server thread, first thing when the server stops. */
    fun serverStopping() {
        Alive.stop()
        stopRecorder()
        saves = null
        LiveSaves.watching = false
        retryAt.clear()
        withoutDisk.clear()
    }

    // ---- leaving

    enum class Stage { PREPARING, ROUTES, PASSING, DONE, FAILED }

    class Leaving(val name: String, @Volatile var quit: Boolean) {
        @Volatile var stage = Stage.PREPARING
        @Volatile var cancelled = false

        /** From here on what happens in this world is not part of the game any more. */
        @Volatile var frozen = false
        val cancellable: Boolean get() = stage == Stage.PREPARING
    }

    /**
     * Client thread, when the player leaves the world or closes the game. True when the game is being passed on first:
     * the caller must not leave, this does it at the end.
     */
    @JvmStatic
    fun tryLeave(mc: Minecraft, quit: Boolean): Boolean {
        leaving?.let {
            if (it.stage == Stage.DONE || it.stage == Stage.FAILED) return false
            if (quit) {
                it.quit = true
                QuietExit.hide(mc)
            }
            return true
        }
        val server = mc.singleplayerServer ?: return false
        val p = peer ?: return false
        val r = recorder ?: return false
        val session = HostController.handoffContext()?.session ?: return false
        if (!p.live || p.gone != null || p.behind > MAX_BEHIND) return false
        val l = Leaving(p.name, quit)
        leaving = l
        QuietExit.begin(mc, quit)
        Thread({ leave(mc, server, session, r, p, l) }, "PermaLAN-HandoffLeave").apply { isDaemon = true }.start()
        return true
    }

    private fun leave(mc: Minecraft, server: IntegratedServer, session: HostSession, r: HostRecorder, p: Peer, l: Leaving) {
        val done = try {
            pass(server, session, r, p, l)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Handoff: failed", e)
            !takeBack(server, session, p, l)
        }
        // The world is the other player's now; what this server still does must not reach them as a cancellation.
        if (done && peer === p) peer = null
        l.stage = if (done) Stage.DONE else Stage.FAILED
        mc.execute {
            // A failed handoff leaves through the ordinary exit, which saves the world to the cloud.
            if (!done) server.execute { if (peer === p) drop(p, "the handoff did not finish") }
            val next = QuietExit.end()
            if (l.quit) {
                if (done) {
                    mc.leaveWorld(MessageScreen(Component.translatable("menu.savingLevel")))
                    tellTooLate(r)
                    PermaLanClient.allowStopNow()
                } else {
                    QuietExit.unhide(mc)
                }
                mc.stop()
            } else if (done) {
                mc.leaveWorld(next)
                tellTooLate(r)
                if (mc.currentScreen !== next) mc.show(next)
            } else {
                mc.leaveWorld(MessageScreen(Component.translatable("menu.savingLevel")))
                mc.show(TitleScreen()) // the screen of the upload to the cloud, if there is one, comes on top
            }
            leaving = null
        }
    }

    /** A mod that writes only when the server stops has to be asked before, see [dev.permalan.compat.ModStores]. */
    private fun tellTooLate(r: HostRecorder) {
        val late = runCatching { r.writtenTooLate() }.getOrElse { return PermaLan.LOG.warn("Handoff: files not compared: {}", it.toString()) }
        if (late.isEmpty()) return
        PermaLan.LOG.warn("Handoff: {} files were only written when the world closed, the next host does not have that: {}", late.size, late.take(12))
    }

    /** True when the other player has the world. */
    private fun pass(server: IntegratedServer, session: HostSession, r: HostRecorder, p: Peer, l: Leaving): Boolean {
        val t0 = System.nanoTime()
        r.post { p.pipe.send(message(Msg.PREPARE)) }
        server.execute { r.last { p.pipe.send(message(Msg.REHEARSE)) } }
        val pace = CatchUp(READY_MILLIS)
        val ready = await(server, r, p, READY_MILLIS) {
            if (!pace.possible(ms(t0), p.behind)) p.gone = p.gone ?: "too slow, ${p.behind} behind"
            l.cancelled || (p.next != null && p.behind <= behindAllowed(ms(t0)))
        }
        val next = p.next
        if (!ready || l.cancelled || next == null) {
            PermaLan.LOG.info("Handoff: not done: {}", if (l.cancelled) "cancelled" else p.gone ?: "${p.name} was not ready in time")
            tell(server, p, LinkMessages.frame(LinkMessages.CANCEL, byteArrayOf()))
            return false
        }
        l.stage = Stage.ROUTES
        PermaLan.LOG.info("Handoff: {} ready after {} ms, {} behind", p.name, ms(t0), p.behind)
        // The others open their way to the next host while they still play here.
        tell(server, p, LinkMessages.frame(LinkMessages.NEXT, next.encode()))
        if (!session.beginHandoff(next.holder)) return !takeBack(server, session, p, l)
        // Only now: an upload that was still running has just changed it.
        val head = session.committedHead ?: return !takeBack(server, session, p, l)

        l.stage = Stage.PASSING
        val frozenAt = System.nanoTime()
        server.submit {
            putAway(server)
            l.frozen = true
            freeze(server, true)
            hold(server, true)
            r.last { p.pipe.send(message(Msg.FINAL) { utf(head) }) }
        }.get(LAST_SAVE_MILLIS, TimeUnit.MILLISECONDS)
        PermaLan.LOG.info("Handoff: last changes collected in {} ms", ms(frozenAt))
        if (!await(server, null, p, VERIFY_MILLIS, VERIFY_LONGEST_MILLIS) { p.verified }) {
            PermaLan.LOG.warn("Handoff: {} did not confirm the world: {}", p.name, p.gone ?: "no answer")
            if (takeBack(server, session, p, l)) return false
        }
        val switch = LinkMessages.frame(LinkMessages.SWITCH, byteArrayOf())
        server.submit {
            Link.toGuest(p.player, switch)
            guests(server, p) { Link.toGuest(it, switch) }
        }.get(5, TimeUnit.SECONDS)
        PermaLan.LOG.info("Handoff: {} has the world, {} ms after stopping it here", p.name, ms(frozenAt))
        // They play there already. This player stays as a safety net until the cloud knows it too.
        if (!session.awaitHandoffTaken(TAKEN_MILLIS)) {
            PermaLan.LOG.warn("Handoff: {} never took the world in the cloud, saving it from here", p.name)
            if (session.cancelHandoff() != HostSession.TakeBack.THEIRS) return false
        }
        session.confirmHandoff()
        // They stay in this world until the other one is open.
        val end = System.nanoTime() + LINGER_MILLIS * 1_000_000
        while (server.playerCount > 1 && System.nanoTime() < end) Thread.sleep(50)
        PermaLan.LOG.info("Handoff: done after {} ms", ms(t0))
        return true
    }

    /** False when it is too late: the other player already owns the world. */
    private fun takeBack(server: IntegratedServer, session: HostSession, p: Peer, l: Leaving): Boolean {
        if (session.handedOff) return false
        if (session.cancelHandoff() == HostSession.TakeBack.THEIRS) return false
        l.frozen = false
        server.execute {
            freeze(server, false)
            hold(server, false)
        }
        tell(server, p, LinkMessages.frame(LinkMessages.CANCEL, byteArrayOf()))
        return true
    }

    private fun hold(server: IntegratedServer, on: Boolean) {
        val message = LinkMessages.frame(LinkMessages.HOLD, byteArrayOf(if (on) 1 else 0))
        for (player in server.playerList.players) if (!isOwner(server, player)) Link.toGuest(player, message)
    }

    /**
     * What a player holds with the mouse or has on a crafting grid is not saved with them: it goes back to the
     * inventory, as when they leave.
     */
    private fun putAway(server: IntegratedServer) {
        for (player in server.playerList.players) {
            if (player.containerMenu !== player.inventoryMenu) player.closeContainer()
            player.doCloseContainer()
        }
    }

    /** To every guest but the successor. */
    private fun tell(server: IntegratedServer, p: Peer, data: ByteArray) =
        server.execute { guests(server, p) { Link.toGuest(it, data) } }

    private fun guests(server: IntegratedServer, except: Peer, action: (ServerPlayer) -> Unit) {
        for (player in server.playerList.players) {
            if (player.uuid != except.id && !isOwner(server, player)) action(player)
        }
    }

    /**
     * Meanwhile does what [serverTick] no longer does; [r] = null when nothing more is recorded. A slow computer that
     * gets on with it has up to [longest]: going on from the cloud takes everybody longer.
     */
    private fun await(
        server: IntegratedServer, r: HostRecorder?, p: Peer, millis: Long, longest: Long = millis, until: () -> Boolean,
    ): Boolean {
        val start = System.nanoTime()
        var end = start + millis * 1_000_000
        var behind = p.behind
        var round = 0
        while (System.nanoTime() < end) {
            if (p.behind != behind) {
                behind = p.behind
                end = minOf(start + longest * 1_000_000, maxOf(end, System.nanoTime() + STEP_MILLIS * 1_000_000))
            }
            if (until()) return true
            if (p.gone != null) return false
            if (round % 100 == 99) PermaLan.LOG.info("Handoff: waiting for {}: {} behind, routes {}", p.name, p.behind, p.next != null)
            if (round++ % 12 == 0) {
                server.execute {
                    r?.flush()
                    if (server.playerList.getPlayer(p.id) == null) p.gone = p.gone ?: "left the game"
                }
            }
            Thread.sleep(20)
        }
        return false
    }

    private fun message(type: Int, body: ByteOut.() -> Unit = {}): ByteArray = zipMessage(ByteOut().u8(type).apply(body).toByteArray())

    private fun ms(since: Long) = (System.nanoTime() - since) / 1_000_000

    private fun freeze(server: IntegratedServer, frozen: Boolean) {
        //? if >=1.20.3 {
        server.tickRateManager().setFrozen(frozen)
        //?} else
        //still = if (frozen) java.lang.ref.WeakReference(server) else null
    }

    //? if <1.20.3 {
    /*@Volatile
    private var still: java.lang.ref.WeakReference<IntegratedServer>? = null

    /^* The game itself cannot stop a world in this version, see FrozenWorldMixin. ^/
    @JvmStatic
    fun isStill(server: net.minecraft.server.MinecraftServer): Boolean = still?.get() === server
    *///?}

    private const val IDLE_MILLIS = 60_000L
    private const val SYNC_RETRY_MILLIS = 30_000L
    private const val RETRY_MILLIS = 10 * 60_000L
    private const val BASE_TIMEOUT_MILLIS = 20 * 60_000L
    private const val READY_MILLIS = 40_000L
    private const val LAST_SAVE_MILLIS = 30_000L
    private const val VERIFY_MILLIS = 20_000L
    private const val VERIFY_LONGEST_MILLIS = 50_000L
    private const val STEP_MILLIS = 10_000L
    private const val TAKEN_MILLIS = 30_000L
    private const val LINGER_MILLIS = 40_000L

    /** Items of work. More than this cannot be done while the player waits. */
    private const val MAX_BEHIND = 2_000
    private const val MAX_QUEUED = 1L shl 20
    private const val FEW_BYTES = 32L shl 10
}
