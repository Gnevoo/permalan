// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import net.minecraft.client.Minecraft
import net.minecraft.server.WorldStem
import net.minecraft.world.level.storage.LevelResource

/**
 * The successor's end: keeps [ShadowWorld] equal to the host's world on a thread of low priority. Messages are decoded
 * on a second thread, because world generation may be waiting for one of them.
 */
class SuccessorReplica(
    private val mc: Minecraft,
    private val levelId: String,
    transmit: (ByteArray) -> Boolean,
    acknowledge: (Long) -> Unit,
    private val events: Events,
    /** Whether there is memory to have the world's data loaded while this player still plays with the host. */
    private val roomy: () -> Boolean = { true },
) {
    interface Events {
        /** The base copy is open and the host can start sending. */
        fun opened()

        /** Everything has been applied and compared: the folder of the world is the host's world. */
        fun verified(world: Ready)

        /** Messages that are not about the contents of the world. Called on the link thread. */
        fun message(type: Int, input: ByteIn)
        fun failed(cause: Throwable)
    }

    /** The finished world with its data already loaded: opening it takes a moment. */
    class Ready(val server: ShadowServer, val stem: WorldStem, val tags: LoadedTags, val rings: Map<String, Map<String, List<net.minecraft.world.level.ChunkPos>>>)

    private val link = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "PermaLAN-ReplicaLink").apply { isDaemon = true } }
    private val pipe = MessagePipe(transmit)
    private val assembler = MessageAssembler(::decode, acknowledge)
    private val decoder = HostDecoder(BlockNames::parse)
    private val blobs = BlobReceiver(HostReplica.DICTIONARY)

    /** In order. Returns false to be called again later, with nothing after it done before. */
    private val work = ConcurrentLinkedQueue<(ShadowWorld) -> Boolean>()

    /** Link thread: what has come since the last [Msg.POINT]. Without the rest of it, it would be half of something. */
    private val since = ArrayList<(ShadowWorld) -> Boolean>()

    /** This world can go on without the host: everything up to a [Msg.POINT] is here. */
    @Volatile
    var hasPoint = false
        private set

    /** The host is leaving and waits for all of it to be done. */
    @Volatile
    private var direct = false

    /** The host is gone: nothing can be asked any more. */
    @Volatile
    private var alone = false

    /** Somebody is waiting for this copy. */
    @Volatile
    private var hurried = false

    @Volatile
    private var shadow: ShadowWorld? = null

    @Volatile
    private var stopped = false

    /** The copy is handed over. The way to the host stays open until [end]: it waits to hear that the copy is complete. */
    @Volatile
    private var complete = false

    /** Shadow thread: the world's data packs have changed. They get to the disk at the end, and only then can be loaded. */
    private var packsChanged = false

    /** Everything the host has saved a moment ago is here: compare it now, there will be less to do at the end. */
    @Volatile
    private var rehearse = false

    /** The world's data for opening it is loaded: see [prepare]. */
    @Volatile
    var prepared = false
        private set

    /**
     * All that takes long is done, or cannot be done ahead. Until then a host that has gone quiet can come back to this
     * copy without anybody having waited for nothing: [finishAlone] is for good, and a new copy may take minutes.
     */
    @Volatile
    var canFinish = false
        private set

    /** The world's data for opening it is loaded, so the game can go on here at once. */
    @Volatile
    var loadedAhead = false
        private set

    @Volatile
    private var finish = false
    private val files = LinkedHashMap<String, ByteArray?>()

    /** Work that has arrived and is not done yet; near 0 when this copy is up to date. */
    val backlog: Int get() = work.size + (shadow?.behind ?: 0)

    private val thread = ShadowThread(::run, "PermaLAN-Shadow").apply {
        isDaemon = true
        priority = Thread.MIN_PRIORITY
    }

    fun start() {
        // The transport may refuse a fragment for a moment; nothing else would try again.
        link.scheduleWithFixedDelay({ if (!stopped) runCatching(pipe::pump).onFailure(::fail) }, 250, 250, TimeUnit.MILLISECONDS)
        alive.add(thread)
        thread.start()
    }

    // ---- link thread

    fun received(fragment: ByteArray) = onLink { assembler.onFragment(fragment) }

    fun acked(total: Long) = onLink { pipe.onAck(total) }

    fun send(message: ByteArray) = onLink { pipe.send(message) }

    private fun onLink(action: () -> Unit) {
        if (stopped) return
        try {
            link.execute {
                try {
                    action()
                } catch (t: Throwable) {
                    fail(t)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Finished: nothing that still arrives matters.
        }
    }

    private fun decode(message: ByteArray) {
        if (alone) return
        val input = ByteIn(unzipMessage(message))
        when (val type = input.u8()) {
            Msg.GEN -> decoder.gen(input).let { m -> queue { it.gen(m) } }
            // Not queued: the shadow thread itself may be waiting for the decoration that needs it.
            Msg.GEN_FULL -> decoder.genFull(input).let { shadow?.genFull(it) }
            Msg.OPS -> decoder.ops(input).let { m -> queue { it.ops(m) } }
            Msg.MARK -> add { it.mark() }
            Msg.BIOMES -> {
                val key = ColumnKey.parse(input.utf())
                val data = input.rest()
                queue { it.biomes(key, data) }
            }
            Msg.LIGHTS -> {
                val key = ColumnKey.parse(input.utf())
                val data = input.rest()
                queue { it.lights(key, data) }
            }
            Msg.REHEARSE -> rehearse = true
            Msg.POINT -> {
                hasPoint = true
                pass()
            }
            Msg.HEAD -> Unit
            Msg.DELETED -> input.utf().let { key ->
                if (key.startsWith(HostRecorder.FILE)) queue { file(key.substring(2), null) }
                else ColumnKey.parse(key).let { column -> queue { it.deleted(column) } }
            }
            Msg.BLOB -> when (val r = blobs.decode(input.rest())) {
                is BlobResult.NeedFull -> pipe.send(ByteOut().u8(Msg.NEED_BLOB).utf(r.key).toByteArray())
                is BlobResult.Ok ->
                    if (r.key.startsWith(HostRecorder.FILE)) queue { file(r.key.substring(2), r.value) }
                    else if (r.key.startsWith(HostRecorder.BLOCK)) {
                        val (at, column) = r.key.substring(2).split('|', limit = 2)
                        ColumnKey.parse(column).let { key -> queue { it.block(key, at, r.value) } }
                    }
                    else ColumnKey.parse(r.key).let { key -> queue { it.column(key, r.value) } }
            }
            else -> events.message(type, input)
        }
    }

    private fun file(path: String, value: ByteArray?) {
        files[path] = value
        if (path.startsWith("datapacks/")) packsChanged = true
    }

    private fun queue(action: (ShadowWorld) -> Unit) = add { action(it); true }

    private fun add(action: (ShadowWorld) -> Boolean) {
        since.add(action)
        if (!hasPoint || direct) pass()
    }

    private fun pass() {
        work.addAll(since)
        since.clear()
    }

    // ---- shadow thread

    /** The host is about to leave and will say when to compare ([Msg.REHEARSE]). */
    fun prepare() {
        direct = true
        hurried = true
        shadow?.hurry = true
        onLink(::pass)
        thread.priority = Thread.NORM_PRIORITY // somebody is waiting now
    }

    /** The host has gone quiet. It may be back at any moment, so nothing is given up yet, only done faster. */
    fun hurry(on: Boolean) {
        hurried = on || direct
        thread.priority = if (hurried) Thread.NORM_PRIORITY else Thread.MIN_PRIORITY
        shadow?.hurry = hurried
    }

    /** The host is gone without a word: goes on from the last moment that is complete here. */
    fun finishAlone() {
        thread.priority = Thread.NORM_PRIORITY
        onLink {
            alone = true
            if (since.isNotEmpty()) PermaLan.LOG.info("Replica: {} changes after the last point are left out", since.size)
            since.clear()
            shadow?.alone()
            finish = true
        }
    }

    /** The host has sent its last message. */
    fun finish() {
        finish = true
    }

    fun stop() {
        stopped = true
        link.shutdownNow()
    }

    /** There is nothing left to say to the host: the world opens here. */
    fun end() = link.shutdown()

    /** Waits until nothing of a copy that has been stopped is open any more. */
    fun awaitEnd(millis: Long) = thread.join(millis)

    private fun run() {
        var server: ShadowServer? = null
        var world: ShadowWorld? = null
        var root: Path? = null
        var next: ShadowServer.Loaded? = null
        try {
            val t0 = System.nanoTime()
            server = ShadowServer(mc, levelId)
            root = server.access.getLevelPath(LevelResource.ROOT)
            val store = ShadowStore(root)
            store.install()
            val minecraft = server.open(server.load { stopped })
            world = ShadowWorld(minecraft, root, store, ::send)
            world.open()
            shadow = world
            // The host may have gone while this was opening.
            if (hurried) world.hurry = true
            if (alone) world.alone()
            PermaLan.LOG.info("Replica: open after {} ms", (System.nanoTime() - t0) / 1_000_000)
            events.opened()
            var leaving = false
            val openedAt = System.nanoTime()
            var comparedAt = openedAt - COMPARE_NANOS
            var compareEvery = COMPARE_NANOS
            var idleAt = openedAt
            var tellAfter = TELL_NANOS
            var movedAt = openedAt
            while (!stopped) {
                ShadowServer.failure(minecraft)?.let { throw IllegalStateException("A chunk could not be generated", it) }
                var progress = false
                while (true) {
                    val action = work.peek() ?: break
                    if (!action(world)) break
                    work.poll()
                    progress = true
                }
                progress = world.step() || progress
                if (rehearse && !finish && work.isEmpty() && world.idle && !world.settle()) {
                    world.verify(rehearsal = true)
                    rehearse = false
                    leaving = true
                }
                if (hasPoint && !leaving && !finish && System.nanoTime() - comparedAt > compareEvery && work.isEmpty() && world.idle) {
                    // Often, but not all the time, while there is a host to ask about what is different.
                    val before = System.nanoTime()
                    world.verify(rehearsal = true, quiet = true)
                    comparedAt = System.nanoTime()
                    compareEvery = maxOf(COMPARE_NANOS, (comparedAt - before) * COMPARE_SHARE)
                }
                if (work.isEmpty() && world.idle) {
                    if (tellAfter > TELL_NANOS) PermaLan.LOG.info("Replica: up to date after {} ms: {}", (System.nanoTime() - idleAt) / 1_000_000, world.pending())
                    idleAt = System.nanoTime()
                    tellAfter = TELL_NANOS
                } else if (System.nanoTime() - idleAt > tellAfter) {
                    PermaLan.LOG.info("Replica: not up to date for {} s: {} messages, {}", tellAfter / 1_000_000_000, work.size, world.pending())
                    tellAfter *= 2
                }
                if (packsChanged) next = null
                // In a big modpack this takes long, and it is most of what everybody waits for if the host disappears: so
                // it comes first, before the rest of what has happened since the copy in the cloud.
                val roomy = roomy()
                val early = roomy && (System.nanoTime() - openedAt > EARLY_NANOS || hurried && !direct)
                val calm = work.isEmpty() && world.idle
                world.pause = !packsChanged && !finish && next == null && early && !calm
                if (!packsChanged && next == null && (calm && (leaving || early) || world.resting)) {
                    PermaLan.LOG.info("Replica: {}, loading the world's data", if (calm) "up to date" else "${world.backlog} things to do")
                    next = server.load { stopped }.also {
                        it.stem.prepareRecipes()
                        dev.permalan.compat.KeptJei.compareAhead(it.stem)
                        dev.permalan.compat.RctAhead.prepare()
                        WarmUp.run()
                    }
                    movedAt = System.nanoTime()
                    PermaLan.LOG.info("Replica: the world's data is loaded")
                }
                if (leaving && (next != null || packsChanged)) prepared = true
                loadedAhead = next != null
                canFinish = next != null || packsChanged || !roomy
                if (finish && work.isEmpty() && world.idle && !world.settle() && world.verify() == 0) break
                if (progress || (work.isEmpty() && world.idle)) {
                    movedAt = System.nanoTime()
                } else if (System.nanoTime() - movedAt > STUCK_NANOS) {
                    throw IllegalStateException("Nothing has moved for a minute with ${world.backlog} things to do")
                }
                if (!progress) LockSupport.parkNanos(1_000_000)
            }
            if (stopped) return
            // Other data packs may put them in other places.
            val rings = if (packsChanged) emptyMap() else RingsAhead.of(minecraft)
            world.close()
            world = null
            val time = files.remove(HostRecorder.TIME)
            for ((path, value) in files) WorldFiles.apply(root, path, value)
            if (time != null) WorldFiles.putTime(root, time)
            val loaded = next ?: server.load { stopped }
            val ready = Ready(server, loaded.refreshed(), loaded.tags, rings)
            next = null
            server = null
            events.verified(ready)
            complete = true
        } catch (t: Throwable) {
            fail(t)
        } finally {
            shadow = null
            try {
                world?.close()
            } catch (t: Throwable) {
                PermaLan.LOG.warn("Replica: shadow world did not close cleanly", t)
            }
            root?.let(RegionHooks::remove)
            next?.let {
                it.stem.close()
                dev.permalan.compat.RctAhead.forget()
            }
            server?.close()
            if (!complete) link.shutdown()
            alive.remove(thread)
        }
    }

    companion object {
        private const val STUCK_NANOS = 60_000_000_000L
        private const val COMPARE_NANOS = 5_000_000_000L
        private const val COMPARE_SHARE = 20L
        private const val TELL_NANOS = 10_000_000_000L
        private const val EARLY_NANOS = 2_000_000_000L
        private val alive = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()

        /**
         * Waits for a copy that has just been dropped. A world must not load its data at the same time: mods that keep
         * it in static fields would be left with that of the copy, and the one that opens needs the memory too.
         */
        fun awaitDropped(millis: Long): Boolean {
            val until = System.nanoTime() + millis * 1_000_000
            for (t in alive) {
                val left = (until - System.nanoTime()) / 1_000_000
                if (left > 0) t.join(left)
                if (t.isAlive) PermaLan.LOG.warn("Replica: the dropped copy is still busy, going on without waiting for it")
            }
            return alive.none { it.isAlive }
        }
    }

    private fun fail(t: Throwable) {
        if (stopped) return
        // Nothing that goes wrong on the way to the host spoils a complete copy: the lease decides about it.
        if (complete) return PermaLan.LOG.warn("Replica: the copy is complete, but the host may not have heard it: {}", t.toString())
        stopped = true
        PermaLan.LOG.warn("Replica: given up, the next host will use the copy in the cloud", t)
        events.failed(t)
    }
}
