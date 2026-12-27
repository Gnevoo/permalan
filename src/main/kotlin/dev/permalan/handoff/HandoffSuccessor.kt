// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.chatMessage
import dev.hopline.compat.mcVersionName
import dev.hopline.compat.show
import dev.hopline.p2p.P2pHost
import dev.hopline.util.Json
import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.Backups
import dev.permalan.client.HandoffScreen
import dev.permalan.client.HostController
import dev.permalan.client.JoinFlow
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.StorageSignalStore
import dev.permalan.join.WorldDownloader
import dev.permalan.lease.AcquireResult
import dev.permalan.join.DiskNeed
import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import dev.permalan.link.Link
import dev.permalan.replica.ByteIn
import dev.permalan.replica.ByteOut
import dev.permalan.replica.Msg
import dev.permalan.replica.SuccessorReplica
import dev.permalan.replica.zipMessage
import dev.permalan.util.AtomicFiles
import dev.permalan.util.GamePort
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsApplier
import dev.permalan.world.WorldSettingsStore
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component

/**
 * The next host's side: keeps a copy of the world while playing as a guest and opens it when the host leaves. The copy
 * is a folder of its own; the player's own copy of this world, if there is one, is not touched until then.
 */
object HandoffSuccessor {
    private const val MARKER = "replica-level"
    private const val LEASE_MILLIS = 60_000L

    /** How often the next host looks at the lease while its copy is not ready. */
    private const val LOOK_MILLIS = 2_000L

    /** The host's connection may only have been gone for a while. */
    private const val ASK_AGAIN_MILLIS = 8_000L

    /** Closing the game does not wait any longer than this for the cloud. */
    private const val GIVE_BACK_MILLIS = 5_000L
    private const val PRELOAD_MILLIS = 12_000L
    private const val DROPPED_MILLIS = 120_000L

    private class NoRoomException(val free: Long, val needed: Long) : IOException("only ${free shr 20} MB of disk left, and it takes ${needed shr 20}")

    /** The world whose player knows already that a copy of it does not fit here. */
    @Volatile
    private var toldNoRoom: String? = null

    /** Complete copies that nobody plays on, until they are closed. */
    private val closing: MutableSet<CountDownLatch> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var run: Run? = null

    /** The world being opened: its settings go in before the other players can. */
    private class Opening(val levelId: String, val port: Int, val settings: WorldSettings, var applied: CompletableFuture<*>? = null)

    private var opening: Opening? = null

    fun register() {
        LinkRouter.onHost(LinkMessages.OFFER) { body -> onOffer(Offer.decode(body)) }
        LinkRouter.onHost(LinkMessages.DATA) { body ->
            run?.takeIf { it.owns(body) }?.replica?.received(body.copyOfRange(1, body.size))
        }
        LinkRouter.onHost(LinkMessages.ACK) { body ->
            run?.takeIf { it.owns(body) }?.replica?.acked(ByteIn(body).run { u8(); long8() })
        }
    }

    private fun onOffer(offer: Offer) {
        val active = ActiveJoin.current() ?: return
        if (active.role != ActiveJoin.ROLE_GUEST || active.cloudId != offer.cloudId) return
        if (run?.dropForHost("replaced") == false) return
        val next = Run(Minecraft.getInstance(), offer, active)
        run = next
        next.start()
    }

    fun cancel() {
        run?.dropForHost("the host does not need it any more")
    }

    /** The connection to the host has ended and in a moment the world may open here. */
    val undecided: Boolean get() = run?.undecided == true

    /** The host has left the world to its successor. False when that is somebody else. */
    fun onSwitch(): Boolean = run?.onSwitch() ?: false

    /** The host is gone and the world is about to go on here. */
    val takingOver: Boolean get() = run?.takingOver == true

    /**
     * Client thread: the host has disappeared, and with it the connection if that is [broken]. False when there is
     * nothing here the game could go on from.
     */
    fun hostLost(host: String, broken: Boolean): Boolean = run?.hostLost(host, broken) ?: false

    /** Client thread: the connection to a [host] that was only quiet so far has ended. False as for [hostLost]. */
    fun cutOff(host: String): Boolean = run?.cutOff(host) ?: false

    /** False when it is too late for the host. */
    fun hostIsBack(): Boolean = run?.hostIsBack() ?: true

    /** Copies the world is being kept for: until they have it, or have given it back. */
    private val keeping = java.util.concurrent.atomic.AtomicInteger()
    private var closingSince: Long? = null
    private var mayClose = false

    /** Client thread: the game is closing. True while it has to give a world back that the others are waiting for. */
    fun delaysClosing(): Boolean {
        if (mayClose || keeping.get() == 0) return false
        val since = closingSince ?: System.nanoTime().also {
            closingSince = it
            run?.stop("the game is closing")
        }
        return (System.nanoTime() - since) / 1_000_000 < GIVE_BACK_MILLIS
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        if (closingSince != null && !mayClose && !delaysClosing()) {
            mayClose = true
            return mc.stop()
        }
        val r = run ?: return
        if (mc.level == null || mc.isLocalServer) r.connectionLost()
    }

    /** Client thread. The port to open the world on, 0 = not yet, null = this is no handoff. */
    fun publishPort(server: IntegratedServer, levelId: String): Int? {
        val o = opening ?: return null
        if (o.levelId != levelId) return null
        val applied = o.applied ?: server.submit { WorldSettingsApplier.apply(server, o.settings) }.also { o.applied = it }
        if (!applied.isDone) return 0
        opening = null
        return o.port
    }

    /** Copies that never became a world of the player (the game was closed meanwhile, for example). */
    fun deleteLeftovers(mc: Minecraft) {
        val caches = mc.gameDirectory.toPath().resolve("permalan-cache")
        if (!Files.isDirectory(caches)) return
        val markers = Files.list(caches).use { s -> s.map { it.resolve(MARKER) }.filter { Files.isRegularFile(it) }.toList() }
        for (m in markers) {
            try {
                discard(mc, m, Files.readString(m).trim())
            } catch (e: Exception) {
                PermaLan.LOG.warn("Handoff: leftover copy not deleted: {}", e.toString())
            }
        }
    }

    private fun discard(mc: Minecraft, marker: Path, levelId: String) {
        val saves = mc.levelSource.baseDir
        val dir = saves.resolve(levelId).normalize()
        val ours = levelId.startsWith("PermaLAN-") && dir.parent == saves.normalize()
        if (ours && PermaLanClient.store.binding(levelId) == null && Files.isDirectory(dir)) {
            Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
        // By now it may name the copy of a later session.
        if (Files.isRegularFile(marker) && Files.readString(marker).trim() == levelId) Files.delete(marker)
    }

    private class Run(val mc: Minecraft, val offer: Offer, val active: ActiveJoin.Session) {
        private val account = PermaLanClient.store.account(active.accountId)
        private val backend: StorageBackend? = account?.let { Backends.forWorld(it, offer.cloudId) }
        private val self = Holder(mc.user.profileId.toString(), mc.user.name)
        private val cacheDir = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(offer.cloudId)
        private val marker = cacheDir.resolve(MARKER)
        private val levelId: String by lazy { JoinFlow.newLevelId(mc, offer.worldName, offer.cloudId) }

        @Volatile
        var replica: SuccessorReplica? = null
            private set

        @Volatile
        private var routes: HostController.PreparedHost? = null

        @Volatile
        private var settings = WorldSettings()

        /** Head of the cloud when the host stopped: this copy continues from there. */
        @Volatile
        private var head = offer.head

        private val lock = Any()
        private var stopped = false
        private var ready: SuccessorReplica.Ready? = null
        private var mayOpen = false
        private var opened = false

        /** The host has disappeared: see [HostLoss]. */
        @Volatile
        private var alone = false

        /** The copy no longer takes anything from the host: there is no way back to it. */
        private var finishing = false

        /** [routes] are for going on without the host, and not for one that is leaving. */
        private var lonelyRoutes = false

        /** Counts how often the host has been away. */
        private var absence = 0

        private val leaseSettled = CountDownLatch(1)
        private val downloadEnded = CountDownLatch(1)

        fun owns(body: ByteArray) = body.isNotEmpty() && body[0].toInt() and 0xFF == offer.session

        fun start() = background("PermaLAN-ReplicaBase") {
            try {
                download()
            } finally {
                downloadEnded.countDown()
            }
        }

        private fun download() {
            val backend = backend ?: throw IOException("no account for this world")
            // It may get the folder of the one before, which writes to it until it is closed.
            if (!SuccessorReplica.awaitDropped(DROPPED_MILLIS) || closing.any { !it.await(DROPPED_MILLIS, TimeUnit.MILLISECONDS) }) {
                throw IOException("the copy before is still open")
            }
            if (isStopped()) return
            deleteLeftovers(mc)
            settings = readSettings(backend)
            val t0 = System.nanoTime()
            WorldDownloader(backend, offer.cloudId, cacheDir, recordHead = false, beforeWriting = ::makeSureItFits)
                .download(offer.head, mc.levelSource.baseDir.resolve(levelId)) { done, total ->
                    if (isStopped()) throw InterruptedException()
                    tellDownloaded(done, total)
                }
            PermaLan.LOG.info("Handoff: base copy of the world ready in {} ms", (System.nanoTime() - t0) / 1_000_000)
            val data = EarlyLoad(PeerReporter.usedBytes)
            val memory = PeerReporter.newMeasure()
            var fitted: Boolean? = null
            val r = SuccessorReplica(
                mc, levelId,
                transmit = { Link.toHost(LinkMessages.data(offer.session, it)) },
                acknowledge = { Link.toHost(LinkMessages.ack(offer.session, it)) },
                events = events,
                // Asked again and again, but only once the copy is open.
                roomy = {
                    memory.sample(System.currentTimeMillis())
                    val needed = data.needed(memory.used)
                    PeerReporter.hasRoom(needed, memory.used).also { fits ->
                        if (fitted != true && fitted != fits) {
                            fitted = fits
                            PermaLan.LOG.info(
                                "Handoff: loading the world's data ahead {}: {} MB in use, up to {} MB more, {} MB at most",
                                if (fits) "fits in memory" else "has to wait for memory", memory.used shr 20, needed shr 20, Runtime.getRuntime().maxMemory() shr 20,
                            )
                        }
                    }
                },
            )
            synchronized(lock) {
                if (stopped) return
                replica = r
                r.start()
            }
            // Not only when it is open: whatever happens to the host until then, what has been played is here.
            send(Msg.BASE_READY) { utf(offer.head) }
        }

        private var downloadedPercent = 0
        private var toldDownloadedAt = 0L

        /** For the players to see. Not too often, it shares the connection with the game. */
        @Synchronized
        private fun tellDownloaded(done: Long, total: Long) {
            val percent = if (total <= 0) return else (done * 100 / total).coerceIn(0, 100).toInt()
            val now = System.nanoTime()
            if (percent <= downloadedPercent || now - toldDownloadedAt < 500_000_000L) return
            downloadedPercent = percent
            toldDownloadedAt = now
            Link.toHost(byteArrayOf(LinkMessages.DOWNLOADED.toByte(), offer.session.toByte(), percent.toByte()))
        }

        /** All of it, also what it takes to save the world in the cloud from here: that is what a host is for. */
        private fun makeSureItFits(world: DiskNeed) {
            val needed = world.toHost(AtomicFiles.sizeOf(cacheDir.resolve("staging")))
            val free = Files.getFileStore(mc.levelSource.baseDir).usableSpace
            if (free < needed) throw NoRoomException(free, needed)
            PermaLan.LOG.info("Handoff: a copy of the world takes {} MB of the {} MB free", needed shr 20, free shr 20)
            AtomicFiles.writeAtomic(marker, levelId)
        }

        private fun readSettings(backend: StorageBackend): WorldSettings = try {
            WorldSettingsStore.read(backend, offer.cloudId).first.also {
                WorldSettingsStore.writeCache(mc.gameDirectory.toPath(), offer.cloudId, it)
            }
        } catch (e: Exception) {
            WorldSettingsStore.readCache(mc.gameDirectory.toPath(), offer.cloudId)
        }

        private val events = object : SuccessorReplica.Events {
            override fun opened() {
                background("PermaLAN-ReplicaProgress") {
                    while (!isStopped()) {
                        val r = replica ?: break
                        send(Msg.PROGRESS) { varInt(r.backlog).u8(if (r.loadedAhead) 1 else 0) }
                        Thread.sleep(if (routes == null) 1_000 else 100)
                    }
                }
            }

            override fun message(type: Int, input: ByteIn) {
                when (type) {
                    Msg.PREPARE -> background("PermaLAN-HandoffRoutes") { prepare() }
                    Msg.FINAL -> {
                        head = input.utf()
                        replica?.finish()
                    }
                }
            }

            override fun verified(world: SuccessorReplica.Ready) {
                val lonely = synchronized(lock) {
                    if (stopped) return@synchronized null
                    ready = world
                    alone
                } ?: return world.server.close()
                if (lonely) {
                    PermaLan.LOG.info("Handoff: the copy is the host's world at its last moment")
                    return openIfReady()
                }
                background("PermaLAN-HandoffLease", ::agree)
            }

            override fun failed(cause: Throwable) = giveUp(cause)
        }

        /** The copy is complete, and the host waits to hear that before it leaves. */
        private fun agree() {
            send(Msg.VERIFIED)
            PermaLan.LOG.info("Handoff: the copy is the host's world")
            openIfReady()
            takeLease()
        }

        /**
         * The host is leaving: a port and a way in for the others, and the world's data loaded ahead. With [away] it has
         * disappeared, and that is the [absence] it is for.
         */
        private fun prepare(away: Int? = null) {
            val backend = backend ?: return
            val lonely = away != null
            if (!lonely) replica?.prepare()
            settings = readSettings(backend)
            val port = GamePort.free()
            val key = mc.gameDirectory.toPath().resolve("permalan").resolve("p2p-key")
            val p2p = P2pHost(StorageSignalStore(backend), offer.cloudId, port, key, useUpnp = true)
            val offered = CompletableFuture<Transport?>()
            background("PermaLAN-HandoffP2p") {
                offered.complete(
                    try {
                        p2p.start()
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Handoff: no P2P route: {}", e.message)
                        null
                    },
                )
            }
            val r = HostController.PreparedHost(levelId, port, p2p, offered) {
                leaseSettled.await(LEASE_MILLIS, TimeUnit.MILLISECONDS)
            }
            r.start()
            val unused = synchronized(lock) {
                val before = routes
                if (stopped || opened || lonely && absence != away || before != null && (lonely || claiming || mayOpen)) return@synchronized r
                routes = r
                lonelyRoutes = lonely
                before
            }
            unused?.stop()
            if (lonely || unused === r) return
            while (!offered.isDone && !isStopped()) Thread.sleep(20)
            val until = System.nanoTime() + PRELOAD_MILLIS * 1_000_000
            while ((alone || replica?.prepared == false && System.nanoTime() < until) && !isStopped()) Thread.sleep(20)
            if (isStopped()) return
            val next = NextHost(self, r.transports())
            send(Msg.READY) { raw(next.encode()) }
        }

        /** The host has offered it to us; it may still take it back while we have not got it. */
        private fun takeLease() {
            try {
                val lease = LeaseManager(backend ?: return, "worlds/${offer.cloudId}/lease.json", self)
                val until = System.nanoTime() + LEASE_MILLIS * 1_000_000
                while (System.nanoTime() < until && !isStopped()) {
                    if (synchronized(lock) { opened }) return // the world's own session takes it
                    val result = try {
                        lease.tryAcquire(routes?.transports() ?: emptyList(), PermaLan.modsHash(), mcVersionName())
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Handoff: lease not reachable: {}", e.message)
                        null
                    }
                    when (result) {
                        is AcquireResult.Acquired -> {
                            val late = synchronized(lock) {
                                mayOpen = !stopped
                                stopped
                            }
                            // The host has cancelled meanwhile and saves the world itself.
                            if (late) lease.release() else PermaLan.LOG.info("Handoff: this player owns the world now")
                            openIfReady()
                            return
                        }
                        is AcquireResult.HeldBy -> {
                            if (alone) return
                            // Not after SWITCH: the host only sends that once it has given up the world for good.
                            if (synchronized(lock) { !mayOpen }) stop("the host took the world back")
                            return
                        }
                        else -> Thread.sleep(500)
                    }
                }
                if (synchronized(lock) { !mayOpen }) stop("the cloud did not answer")
            } finally {
                leaseSettled.countDown()
            }
        }

        val takingOver: Boolean get() = alone && !synchronized(lock) { stopped }

        fun hostLost(host: String, broken: Boolean): Boolean {
            val r = replica ?: return false
            val away = synchronized(lock) {
                if (stopped || opened) return false
                if (alone) return true
                if (ready == null && !r.hasPoint) return false
                alone = true
                if (broken || ready != null) finishAlone() else r.hurry(true)
                absence
            }
            if (routes == null) background("PermaLAN-HandoffRoutes") { prepare(away) }
            background("PermaLAN-HandoffTakeOver") { takeFrom(host, away) }
            return true
        }

        fun cutOff(host: String): Boolean {
            val held = synchronized(lock) {
                (alone && !stopped).also { if (it) finishAlone() }
            }
            // It had answered in the meantime, and the copy went on.
            return held || hostLost(host, broken = true)
        }

        /** Holds the lock. */
        private fun finishAlone() {
            if (finishing) return
            finishing = true
            if (ready == null) replica?.finishAlone()
        }

        fun hostIsBack(): Boolean {
            synchronized(lock) {
                if (mayOpen || claiming) return false
                if (!alone || goOn()) return true
                hostIsBack = true
            }
            stop(LinkMessages.HOST_IS_BACK)
            return true
        }

        /**
         * Holds the lock. The host was only quiet: a computer with too much to do, for example. The copy has gone on
         * taking what came, and making a new one takes more than a minute in a big modpack.
         */
        private fun goOn(): Boolean {
            if (finishing || stopped) return false
            alone = false
            absence++
            replica?.hurry(false)
            val unused = routes?.takeIf { lonelyRoutes }
            if (unused != null) {
                routes = null
                background("PermaLAN-HandoffCleanup") { unused.stop() }
            }
            PermaLan.LOG.info("Handoff: the copy of the world goes on")
            if (ready != null) background("PermaLAN-HandoffLease", ::agree)
            return true
        }

        /** The cloud is being told that the world is this player's. Until it has answered nobody knows whose it is. */
        private var claiming = false
        private var hostIsBack = false

        /** Makes sure that the host is gone and takes the world from it. Without the cloud there is no way to know. */
        private fun takeFrom(host: String, away: Int) {
            val over = { synchronized(lock) { stopped || opened || absence != away } }
            val canOpen = { synchronized(lock) { ready != null } && routes != null && HostLoss.isSure }
            val manager = LeaseManager(backend ?: return, "worlds/${offer.cloudId}/lease.json", self)
            var claimed = false
            try {
                val wait = TakeOverWait()
                val mustReserve = { HostLoss.isSure && wait.shouldReserve }
                var asked = false
                var askedAt = 0L
                var again: CompletableFuture<Boolean>? = null
                var returned = false
                var last: Lease? = null
                while (!over()) {
                    if (wait.isCloudSilent) return stop("the cloud did not answer")
                    if (wait.isTooLong) return stop("the copy was not ready in time")
                    val status = try {
                        manager.status()
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Handoff: lease not reachable: {}", e.message)
                        Thread.sleep(500)
                        continue
                    }
                    wait.cloudAnswered()
                    if (over()) return
                    val lease = HostLoss.leaseOf(status) ?: return stop("the cloud does not know the world")
                    if (lease.holder?.id == self.id) {
                        // Either the ordinary way was faster, or it is ours and only the answer was lost on the way.
                        if (!claimed) return
                    } else {
                        synchronized(lock) {
                            if (absence != away) return
                            claiming = false
                        }
                        if (lease.holder?.id != host) return stop("${lease.holder?.name} has the world")
                        if (lease.state == LeaseState.IDLE) return stop("the host has closed the world")
                        // It is there and saves the world in the cloud, only not playing any more.
                        if (status is LeaseStatus.Alive && lease.startPhase == LeaseManager.PHASE_CLOSING) {
                            if (wait.elapsed > TakeOverWait.CLOUD_MILLIS) return stop("the host is saving the world")
                            Thread.sleep(500)
                            continue
                        }
                        if (last != null && last.epoch != lease.epoch) {
                            if (lease.state != LeaseState.HOSTING) return stop("the host is opening the world again")
                            // Written after it was lost here: it is alive, even if there should be no way to it.
                            returned = true
                            asked = false
                        }
                        last = lease
                    }
                    if (!asked) {
                        if (HostLoss.answers(active, lease.transports, over)) return stillThere(away)
                        if (over()) return
                        if (returned) return stop("the host has the world again, and there is no way to it from here")
                        PermaLan.LOG.info("Handoff: the host does not answer in any way, {} ms", wait.elapsed)
                        asked = true
                        askedAt = wait.elapsed
                        again = null
                    }
                    if (!claimed) {
                        if (again?.getNow(false) == true) return stillThere(away)
                        if (wait.elapsed - askedAt > ASK_AGAIN_MILLIS) {
                            askedAt = wait.elapsed
                            again = CompletableFuture<Boolean>().also { answer ->
                                background("PermaLAN-HandoffAsk") { answer.complete(HostLoss.answers(active, lease.transports, over)) }
                            }
                        }
                    }
                    val until = System.nanoTime() + LOOK_MILLIS * 1_000_000
                    while (true) {
                        synchronized(lock) {
                            if (absence != away) return
                            if (HostLoss.isCutOff || replica?.canFinish == true || mustReserve()) finishAlone()
                        }
                        if (canOpen() || mustReserve() || over() || System.nanoTime() > until) break
                        Thread.sleep(20)
                    }
                    // The others look for the world as soon as the lease says that it is here.
                    val open = canOpen()
                    if (!open && !mustReserve()) continue
                    synchronized(lock) {
                        if (stopped || hostIsBack || absence != away) return
                        claiming = true
                    }
                    if (!claimed) keeping.incrementAndGet()
                    claimed = true
                    val result = try {
                        if (open) manager.takeOver(last!!, routes!!.transports(), PermaLan.modsHash(), mcVersionName())
                        else manager.reserve(last!!, PermaLan.modsHash(), mcVersionName())
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Handoff: lease not reachable: {}", e.message)
                        Thread.sleep(500)
                        continue
                    }
                    if (result !is AcquireResult.Acquired) continue
                    if (!open) {
                        if (wait.reserved()) PermaLan.LOG.info("Handoff: the copy is not ready yet, the world is kept for this player, {} ms", wait.elapsed)
                        continue
                    }
                    result.lease.head?.let { head = it }
                    synchronized(lock) {
                        if (stopped) return
                        mayOpen = true
                    }
                    PermaLan.LOG.info("Handoff: this player owns the world now, {} ms after losing the host", wait.elapsed)
                    return openIfReady()
                }
            } finally {
                // Nobody should wait for a world that does not come.
                if (claimed && synchronized(lock) { stopped }) {
                    try {
                        if (manager.release()) PermaLan.LOG.info("Handoff: the world is free for the others")
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Handoff: the world could not be given back: {}", e.message)
                    }
                }
                if (claimed) keeping.decrementAndGet()
                if (synchronized(lock) { absence == away }) leaseSettled.countDown()
            }
        }

        /** It answers another way: it was only quiet, or it was this player's connection. */
        private fun stillThere(away: Int) {
            if (synchronized(lock) { absence != away || !HostLoss.isCutOff && goOn() }) return
            stop("the host still answers")
        }

        fun onSwitch(): Boolean {
            if (synchronized(lock) { stopped || ready == null }) return false
            allowOpen()
            return true
        }

        private fun allowOpen() {
            synchronized(lock) { mayOpen = true }
            openIfReady()
        }

        private fun openIfReady() {
            mc.execute {
                val world = synchronized(lock) {
                    if (stopped || opened || !mayOpen) return@execute
                    val w = ready ?: return@execute
                    opened = true
                    w
                }
                if (Seamless.fits(mc)) {
                    enter(world)
                } else {
                    Curtain.before(mc, Component.translatable("permalan.handoff.opening")) { enter(world) }
                }
            }
        }

        private fun enter(world: SuccessorReplica.Ready) {
            replica?.end()
            try {
                open(world)
            } catch (t: Throwable) {
                // The copy is complete, belongs to this player and is the one that opens next time.
                PermaLan.LOG.error("Handoff: could not open the world, trying the ordinary way", t)
                HostController.prepared = null
                routes?.stop()
                Seamless.abandon(mc)
                world.server.close()
                mc.show(HandoffScreen(active, resume = true))
            } finally {
                if (run === this) run = null
            }
        }

        private fun open(world: SuccessorReplica.Ready) {
            val t0 = System.nanoTime()
            val routes = routes
            val store = PermaLanClient.store
            // The player's previous copy of this world makes way, as when a newer one is downloaded.
            val previous = store.bindingForCloud(offer.cloudId)?.levelId
            AtomicFiles.writeAtomic(cacheDir.resolve("state.json"), Json.default.toJson(mapOf("lastHead" to head)))
            store.bindRemote(levelId, active.accountId, offer.cloudId)
            Files.deleteIfExists(marker)
            if (previous != null && previous != levelId) {
                store.unbind(previous)
                val dir = mc.levelSource.baseDir.resolve(previous)
                background("PermaLAN-HandoffBackup") {
                    if (Files.isDirectory(dir)) Backups.store(mc).adoptReplaced(dir, offer.worldName)
                }
            }
            ActiveJoin.set(offer.cloudId, active.accountId, active.worldName, active.selfName, ActiveJoin.ROLE_HOST, self.id)
            routes?.guests = mc.connection?.onlinePlayerIds.orEmpty().filterTo(HashSet()) { it.toString() != self.id && it.toString() != active.hostId }
            HostController.prepared = routes
            opening = Opening(levelId, routes?.port ?: GamePort.free(), settings)
            PermaLanClient.requestAutoPublish(levelId)
            val open = {
                dev.permalan.compat.ModLeftovers.clear()
                world.tags.bindAgain()
                //? if >=26.1 {
                /*Curtain.whileOpening { mc.doWorldLoad(world.server.access, world.server.packs, world.stem, java.util.Optional.empty(), false) }
                *///?} else if >=1.20.5 {
                mc.doWorldLoad(world.server.access, world.server.packs, world.stem, false)
                //?} else
                //mc.doWorldLoad(levelId, world.server.access, world.server.packs, world.stem, false)
            }
            Seamless.open(mc, leave = { JoinFlow.closeActiveP2p() }) { dev.permalan.replica.RingsAhead.during(world.rings, open) }
            PermaLan.LOG.info("Handoff: world open after {} ms", (System.nanoTime() - t0) / 1_000_000)
        }

        /** The copy is complete and the lease is about to say whose the world is. */
        val undecided: Boolean get() = synchronized(lock) { ready != null && !stopped && !opened }

        /** Disconnected from the host. With a finished copy the lease decides; without one the cloud has the world. */
        fun connectionLost() {
            if (alone || synchronized(lock) { ready == null }) stop("the connection to the host ended")
        }

        private fun giveUp(cause: Throwable) {
            if (isStopped()) return
            PermaLan.LOG.warn("Handoff: this computer cannot keep a copy of the world: {}", cause.toString())
            Link.toHost(ByteOut().u8(LinkMessages.GIVE_UP).u8(offer.session).utf(if (cause is NoRoomException) LinkMessages.NO_ROOM else cause.javaClass.simpleName).toByteArray())
            if (cause is NoRoomException) tellNoRoom(cause)
            drop("it failed", byHost = false, tell = false)
        }

        private fun tellNoRoom(cause: NoRoomException) {
            if (toldNoRoom == offer.cloudId) return
            toldNoRoom = offer.cloudId
            val text = Component.translatable("permalan.handoff.no_room", Gigabytes.atMost(cause.free), Gigabytes.atLeast(cause.needed))
            mc.execute { mc.chatMessage(Component.literal("[PermaLAN] ").append(text)) }
        }

        fun stop(reason: String) {
            drop(reason, byHost = false)
        }

        /** False when the host comes too late: the world is this player's, or the cloud is being told so. */
        fun dropForHost(reason: String): Boolean = drop(reason, byHost = true)

        private fun drop(reason: String, byHost: Boolean, tell: Boolean = !byHost): Boolean {
            val closed = CountDownLatch(1)
            val world = synchronized(lock) {
                if (stopped) return true
                // Once the world is this player's there is no way back.
                if (opened || mayOpen || byHost && claiming) return false
                stopped = true
                ready?.also { closing.add(closed) }
            }
            PermaLan.LOG.info("Handoff: copy of the world dropped: {}", reason)
            // Perhaps it is still there after all, and must not count on this copy.
            if (tell && (alone || absence > 0)) Link.toHost(ByteOut().u8(LinkMessages.GIVE_UP).u8(offer.session).utf(LinkMessages.HOST_IS_BACK).toByteArray())
            if (run === this) run = null
            replica?.stop()
            background("PermaLAN-HandoffCleanup") {
                try {
                    world?.server?.close()
                } finally {
                    closing.remove(closed)
                    closed.countDown()
                }
                routes?.stop()
                downloadEnded.await(5, TimeUnit.MINUTES)
                replica?.awaitEnd(DROPPED_MILLIS)
                // The shadow server needs a moment to let go of its files.
                for (attempt in 1..20) {
                    Thread.sleep(500)
                    if (run?.levelId == levelId) return@background
                    try {
                        discard(mc, marker, levelId)
                        return@background
                    } catch (_: IOException) {
                    }
                }
                PermaLan.LOG.warn("Handoff: the copy will be deleted at the next start")
            }
            return true
        }

        private fun isStopped() = synchronized(lock) { stopped || opened }

        private fun send(type: Int, body: ByteOut.() -> Unit = {}) {
            replica?.send(zipMessage(ByteOut().u8(type).apply(body).toByteArray()))
        }

        private fun background(name: String, action: () -> Unit) {
            Thread({
                try {
                    action()
                } catch (_: InterruptedException) {
                } catch (t: Throwable) {
                    giveUp(t)
                }
            }, name).apply { isDaemon = true }.start()
        }
    }
}
