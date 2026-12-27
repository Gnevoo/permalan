// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import dev.permalan.replica.gen.GenHooks
import dev.permalan.replica.gen.GenTrace
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.dimension.DimensionType

/**
 * Records the hosted world into a [ReplicaLog] and feeds the successor's [HostReplica]. Changes are collected where
 * they happen (server thread, worldgen threads, storage threads) and handled on one thread of its own.
 */
class HostRecorder(private val server: MinecraftServer, private val root: Path, head: String?) : AutoCloseable {
    private val thread = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "PermaLAN-Replica").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
    }
    private val log = ReplicaLog()
    private val files = WorldFiles(root) { RegionHooks.workers(root).keys }
    private var replica: HostReplica? = null

    /** A column as it was [at] some moment. */
    private class Taken(val tag: CompoundTag?, val at: Long)

    private val lock = Any()
    private var changed = IdentityHashMap<LevelChunk, Int2ObjectOpenHashMap<BlockState>>()
    private var columns = LinkedHashMap<ColumnKey, Taken>()
    private var recorded = LinkedHashMap<ColumnKey, Taken>()

    /** Under the lock, like the rest. */
    private val departures = Departures<ColumnKey>()

    private fun moment(): Long = synchronized(lock) { departures.now() }

    /** Replica thread: the columns of entities and the like that have something stored, by folder. */
    private val present = HashMap<String, LongOpenHashSet>()
    private val folders = HashMap<ResourceKey<Level>, String>()

    @Volatile
    private var closed = false

    /** Chunks saved only to see whether they come past here, and whether one ever has. */
    private val probes = java.util.concurrent.ConcurrentHashMap.newKeySet<ColumnKey>()

    @Volatile
    private var watching = false

    /** Chunks that another mod is storing by itself, on their way here. */
    private val coming = java.util.concurrent.ConcurrentHashMap.newKeySet<ColumnKey>()

    @Volatile
    private var lastStored = 0L

    init {
        post {
            log.start(head)
            files.baseline()
        }
        RegionHooks.install(root, object : RegionHooks.Sink {
            override fun accepts(folder: String) = true
            override fun load(folder: String, x: Int, z: Int, tag: CompoundTag) = tag
            override fun moment() = this@HostRecorder.moment()
            override fun store(folder: String, x: Int, z: Int, tag: CompoundTag?, moment: Long): CompoundTag? {
                val key = ColumnKey(folder, x, z)
                synchronized(lock) {
                    // Unfinished chunks are not told when they leave.
                    val at = if (tag != null && isChunks(folder) && !ChunkNbt.isFull(tag)) moment else departures.arrives(key, moment)
                    if ((columns[key]?.at ?: 0L) < at) columns[key] = Taken(tag, at)
                    recorded[key]?.let { if (it.at < at) recorded.remove(key) }
                }
                if (tag != null && probes.remove(key)) watching = true
                coming.remove(key)
                lastStored = System.nanoTime()
                return tag
            }
        })
        RegionHooks.saves = object : RegionHooks.Saves {
            override fun begin(chunk: LevelChunk, byAMod: Boolean) {
                val key = key(chunk) ?: return
                if (byAMod) coming.add(key)
                synchronized(lock) { departures.leaves(key) }
            }

            override fun nothing(chunk: LevelChunk) {
                val key = key(chunk) ?: return
                synchronized(lock) { departures.stays(key) }
            }

            private fun key(chunk: LevelChunk): ColumnKey? {
                val level = chunk.level as? ServerLevel ?: return null
                return if (level.server === server) ColumnKey(folder(level), chunk.pos.minBlockX shr 4, chunk.pos.minBlockZ shr 4) else null
            }
        }
        // After the hook: whatever was on its way to the disk before it is waited for, the rest comes through it.
        post(::findStored)
        GenHooks.install(server, object : GenHooks.Listener {
            override fun begin(level: ServerLevel, x: Int, z: Int): GenTrace.Expected = GenTrace.Expected.NONE
            override fun end(level: ServerLevel, x: Int, z: Int, trace: GenTrace) {
                val record = GenRecord(folder(level), x, z, trace.lights(), trace.segments())
                post {
                    log.gen(record)
                    replica?.gen(record)
                }
            }
        })
        BlockHook.listener = BlockHook.Listener { level, chunk, pos, state ->
            if (level.server === server) {
                val at = (pos.y shl 8) or ((pos.z and 15) shl 4) or (pos.x and 15)
                synchronized(lock) { changed.getOrPut(chunk) { Int2ObjectOpenHashMap() }.put(at, state) }
            }
        }
    }

    /** The folder with the chunks of a level, relative to the world: how both ends call the dimension. */
    fun folder(level: ServerLevel): String = synchronized(folders) {
        folders.getOrPut(level.dimension()) { regionFolder(root, level) }
    }

    /** Hands over what has been collected. Once a second, and on the server thread before [mark] and at the end. */
    fun flush() {
        val blocks: Map<LevelChunk, Int2ObjectOpenHashMap<BlockState>>
        val stored: Map<ColumnKey, Taken>
        val taken: Map<ColumnKey, Taken>
        val now: Long
        synchronized(lock) {
            now = departures.now()
            blocks = changed
            stored = columns
            taken = recorded
            changed = IdentityHashMap()
            columns = LinkedHashMap()
            recorded = LinkedHashMap()
        }
        if (blocks.isEmpty() && stored.isEmpty() && taken.isEmpty()) return
        post {
            log.nextRound(now)
            val sections = sections(blocks)
            log.ops(sections)
            replica?.ops(sections)
            // After the blocks: a stored chunk may already contain them, and its hash is checked against ours.
            for ((key, column) in stored) column(key, column)
            for ((key, column) in taken) column(key, column)
        }
    }

    /** Server thread: like [flush], with everything that belongs together at this moment. */
    fun point(at: LiveSaves.Point, stores: List<String>) {
        flush()
        val now = moment()
        val written = if (at.stores) BackgroundSaves.pending(server) else null
        post {
            for ((key, all) in at.blocks) for (tag in all) block(key, tag, now)
            file(TIME, WorldFiles.plain(ChunkNbt.toBytes(at.time)))
            for ((path, tag) in at.players) file(path, WorldFiles.plain(ChunkNbt.toBytes(tag)))
            written?.join()
            if (at.stores) for ((path, value) in files.changes(stores)) file(path, value)
            replica?.point()
        }
    }

    /** Server thread: a column as it is now, which is not being stored. */
    fun record(key: ColumnKey, tag: CompoundTag?) {
        synchronized(lock) { recorded[key] = Taken(tag, departures.now()) }
    }

    /** Server thread: what [action] would store. */
    fun recordOnly(action: () -> Unit) = RegionHooks.record({ folder, x, z, tag -> record(ColumnKey(folder, x, z), tag) }, action)

    private class Newer(val at: Long, val value: ByteArray)

    /** Replica thread: the [BLOCK] blobs that are newer than the stored chunk. */
    private val blocks = HashMap<ColumnKey, HashMap<String, Newer>>()

    private fun block(key: ColumnKey, tag: CompoundTag, at: Long) {
        val name = "$BLOCK${ChunkNbt.position(tag) ?: return}|$key"
        val value = ChunkNbt.toBytes(tag)
        blocks.getOrPut(key) { HashMap() }[name] = Newer(at, value)
        log.blob(name, value)
        replica?.blob(name, value)
    }

    private val sentFiles = HashMap<String, Long>()

    /** Replica thread. */
    private fun file(path: String, value: ByteArray?) {
        val hash = if (value == null) 0L else hash64(value)
        if (sentFiles.put(path, hash) == hash) return
        log.blob(FILE + path, value)
        replica?.blob(FILE + path, value)
    }

    private fun sections(blocks: Map<LevelChunk, Int2ObjectOpenHashMap<BlockState>>): Map<SectionKey, SectionOps> {
        val out = LinkedHashMap<SectionKey, SectionOps>()
        for ((chunk, states) in blocks) {
            val folder = folder(chunk.level as ServerLevel)
            val x = chunk.pos.minBlockX shr 4
            val z = chunk.pos.minBlockZ shr 4
            for (e in states.int2ObjectEntrySet()) {
                val y = e.intKey shr 8
                out.getOrPut(SectionKey(folder, x, y shr 4, z)) { SectionOps() }[(y and 15 shl 8) or (e.intKey and 255)] = e.value
            }
        }
        return out
    }

    private fun findStored() {
        for ((folder, worker) in RegionHooks.workers(root)) {
            if (isChunks(folder)) continue
            worker.synchronize(false).join()
            present[folder] = storedColumns(root.resolve(folder))
        }
    }

    /** Replica thread: from when the last known state of each column is. */
    private val newest = HashMap<ColumnKey, Long>()

    private fun column(key: ColumnKey, taken: Taken) {
        // Taken before, and only stored after something newer has been recorded.
        if ((newest[key] ?: 0L) > taken.at) return
        newest[key] = taken.at
        val tag = taken.tag
        val at = (key.x.toLong() shl 32) or (key.z.toLong() and 0xFFFFFFFFL)
        if (tag == null) {
            // Minecraft says so of every chunk without entities; only news when there was something before.
            if (isChunks(key.folder) || present[key.folder]?.remove(at) == false) return
            log.blob(key.toString(), null)
            replica?.blob(key.toString(), null)
            return
        }
        if (!isChunks(key.folder)) present[key.folder]?.add(at)
        var replaces = false
        val value = if (isChunks(key.folder)) {
            // Unfinished chunks are the successor's own business: nobody has seen them yet.
            if (!ChunkNbt.isFull(tag)) {
                // Taken for unfinished, the next host would be left without it and nobody would notice.
                if (ChunkNbt.status(tag) == null) throw WireException("Chunk data in an unknown form: ${ChunkNbt.keys(tag)}")
                return
            }
            log.stored(key, taken.at)
            blocks[key]?.let { all ->
                for (name in all.filterValues { it.at < taken.at }.keys) {
                    replaces = true
                    all.remove(name)
                    log.forget(name)
                    replica?.forget(name)
                }
                if (all.isEmpty()) blocks.remove(key)
            }
            HostReplica.columnBlob(ChunkNbt.split(tag))
        } else {
            ChunkNbt.toBytes(tag)
        }
        log.blob(key.toString(), value)
        // Sent already as the answer to a question, it has got older ones on top of it there.
        if (replica?.blob(key.toString(), value) == false && replaces) replica?.again(key.toString(), value)
        // They have changed between the moment this was taken and now, and would be back in the state of then.
        blocks[key]?.forEach { (name, newer) ->
            log.again(name, newer.value)
            replica?.again(name, newer.value)
        }
        if (isChunks(key.folder)) asked.remove(key)?.invoke(tag)
    }

    /** After Minecraft has written its files (each save). [anytime]: nobody else has been asked to. */
    fun saved(anytime: Boolean = false) {
        val written = BackgroundSaves.pending(server)
        post {
            written?.join()
            for ((path, value) in files.changes(anytime = anytime)) file(path, value)
        }
    }

    /** Server thread: [save] writes the copy that will be uploaded. Both ends forget the worldgen heights at this point. */
    fun mark(id: Long, save: () -> Unit) = GenHooks.paused(server) {
        flush()
        save()
        SkippedChunks.save(server)
        probe()
        flush()
        GenHooks.heights(server)?.clear()
        post {
            log.mark(id)
            replica?.mark()
        }
    }

    /** After the world has been passed on and closed: files that only now have what the next host should have had. */
    fun writtenTooLate(): List<String> = files.writtenSince().filterNot(USUAL::containsMatchIn)

    /** Server thread: saves and hands over everything as it is now, then [then] on the replica thread. */
    fun last(then: () -> Unit) {
        Light.settle(server, 1_000)
        GenHooks.paused(server) {
            flush() // What is stored from here on has all of these changes.
            server.saveEverything(true, false, true)
            dev.permalan.compat.ModStores.save(server, all = true)
            SkippedChunks.save(server)
            probe()
        }
        // Mods with their own storage may still be turning chunks into data on other threads.
        val foreign = RegionHooks.workers(root).values.any { it.javaClass != net.minecraft.world.level.chunk.storage.IOWorker::class.java }
        val end = System.nanoTime() + COMING_NANOS
        val from = System.nanoTime()
        server.managedBlock {
            val now = System.nanoTime()
            coming.isEmpty() && (!foreign || now - maxOf(lastStored, from) > QUIET_NANOS) || now - end > 0
        }
        if (coming.isNotEmpty()) throw WireException("${coming.size} chunks are still being stored by another mod")
        BackgroundSaves.saveData(server)
        BackgroundSaves.pending(server)?.join()
        // Chunks are turned into data on the storage threads, in order: when this answers, they all have been.
        for (w in RegionHooks.workers(root).values) RegionHooks.direct { w.loadAsync(ChunkPos(0, 0)) }.join()
        checkWatching()
        flush()
        saved()
        post(then)
    }

    fun committed(id: Long, head: String) = post {
        checkWatching()
        log.committed(id, head)
        replica?.committed(head)
    }

    /**
     * Some mods replace the way worlds are stored. If chunks do not come past here the copy would lack things without
     * anybody noticing, so one that is always there is saved to see.
     */
    private fun probe() {
        val player = server.playerList.players.firstOrNull() ?: return
        val level = player.level() as? ServerLevel ?: return
        val chunk = level.chunkSource.getChunkNow(player.blockX shr 4, player.blockZ shr 4) ?: return
        //? if >=1.21.2 {
        /*chunk.markUnsaved()
        *///?} else
        chunk.setUnsaved(true)
        probes.add(ColumnKey(folder(level), player.blockX shr 4, player.blockZ shr 4))
        (level.chunkSource.chunkMap as dev.permalan.mixin.ChunkMapAccessor).`permalan$save`(chunk)
    }

    private fun checkWatching() {
        if (probes.isNotEmpty() || !watching) throw WireException("Another mod stores this world in a way that cannot be followed")
    }

    /** Copy the successor has to start from, or null while there is none. [use] runs on the replica thread. */
    fun attach(send: (ByteArray) -> Unit, use: (HostReplica, String?) -> Unit) = post {
        val r = HostReplica(log, world, send)
        replica = r
        asked.clear()
        val head = log.head
        if (head != null) r.begin(head)
        use(r, head)
    }

    fun detach() = post {
        replica = null
        asked.clear()
        log.pinned = null
        log.prune()
    }

    /** Runs on the replica thread, after everything handed over before. */
    fun post(action: () -> Unit) {
        if (closed) return
        try {
            thread.execute {
                try {
                    action()
                } catch (t: Throwable) {
                    PermaLan.LOG.error("Replica: host side failed", t)
                    failed?.invoke()
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closed by another thread in this very moment.
        }
    }

    /** Something went wrong here: the current replica can no longer be trusted. */
    @Volatile
    var failed: (() -> Unit)? = null

    /** Replica thread: what the successor waits for. One that is stored in the meantime is the answer, being newer. */
    private val asked = HashMap<ColumnKey, (CompoundTag) -> Unit>()

    private val world = object : HostWorld {
        override fun readColumn(key: ColumnKey, then: (CompoundTag) -> Unit) {
            val worker = RegionHooks.workers(root)[key.folder] ?: return
            asked[key] = then
            // Not waited for: on a slow disk everything else would be late, and be missing if this computer goes away.
            RegionHooks.direct { worker.loadAsync(ChunkPos(key.x, key.z)) }.whenComplete { stored, failure ->
                post {
                    if (asked[key] === then) {
                        asked.remove(key)
                        if (failure != null) throw failure
                        stored.orElse(null)?.let(then)
                    }
                }
            }
        }

        override fun section(chunk: CompoundTag, y: Int) = BlockNames.section(chunk, y)
        override fun newer(key: ColumnKey) = blocks[key]?.mapValues { it.value.value }.orEmpty()
    }

    override fun close() {
        closed = true
        BlockHook.listener = null
        RegionHooks.saves = null
        GenHooks.remove(server)
        RegionHooks.remove(root)
        thread.shutdown()
    }

    companion object {
        /** Prefix of the blobs that are files and not columns. */
        const val FILE = "f|"

        /** Prefix of the block entities that have changed after their chunk was stored: position, then the chunk. */
        const val BLOCK = "e|"

        /** Not a file of its own: these go into level.dat. */
        const val TIME = "level.dat#time"
        private const val QUIET_NANOS = 300_000_000L

        /** What Minecraft itself saves is in the copy, and goes on a little here until the world closes. */
        private val USUAL = Regex("^(level\\.dat|playerdata/|players/|stats/|advancements/)|\\.mc[ac]$|(^|/)data/[^/]+\\.dat$|[._]old$")

        private const val COMING_NANOS = 10_000_000_000L

        /** From the headers of the region files: 4 KB of each one. */
        internal fun storedColumns(folder: Path): LongOpenHashSet {
            val out = LongOpenHashSet()
            if (!Files.isDirectory(folder)) return out
            val name = Regex("""r\.(-?\d+)\.(-?\d+)\.mca""")
            Files.list(folder).use { s -> s.toList() }.forEach { file ->
                val (rx, rz) = name.matchEntire(file.fileName.toString())?.destructured ?: return@forEach
                val header = Files.newInputStream(file).use { it.readNBytes(4096) }
                val offsets = ByteBuffer.wrap(header).asIntBuffer()
                for (i in 0 until offsets.remaining()) {
                    if (offsets[i] == 0) continue
                    val x = (rx.toInt() shl 5) + (i and 31)
                    val z = (rz.toInt() shl 5) + (i shr 5)
                    out.add((x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL))
                }
            }
            return out
        }

        fun isChunks(folder: String) = folder == "region" || folder.endsWith("/region")

        fun regionFolder(root: Path, level: ServerLevel): String =
            RegionHooks.normal(root).relativize(RegionHooks.normal(DimensionType.getStorageFolder(level.dimension(), root).resolve("region")))
                .toString().replace('\\', '/')
    }
}
