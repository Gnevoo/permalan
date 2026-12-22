package dev.permalan.replica

import dev.permalan.PermaLan
import dev.permalan.mixin.ChunkMapAccessor
import dev.permalan.mixin.ServerChunkCacheAccessor
import dev.permalan.replica.gen.GenHooks
import dev.permalan.replica.gen.GenTrace
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunk
//? if >=1.20.5 {
import net.minecraft.world.level.chunk.status.ChunkStatus
//?} else
//import net.minecraft.world.level.chunk.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import java.nio.file.Path

/** What goes to and comes from the shadow world's disk. Installed before its levels exist. */
class ShadowStore(private val root: Path) : RegionHooks.Sink {
    /** The host's stored chunk: hashes of its blocks and light, and everything else. */
    class Column(val hash: Long, val light: Long, val rest: ByteArray)

    val columns = ConcurrentHashMap<ColumnKey, Column>()
    val biomes = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** The host's light, where this world has come to another result. */
    val lights = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** What this world has stored of each chunk, to compare. */
    val stored = ConcurrentHashMap<ColumnKey, ChunkNbt.Column>()
    private val hidden = ConcurrentHashMap<ColumnKey, CompoundTag>()

    /** Chunks that an earlier version of Minecraft wrote, as they are on the disk. */
    private val old = ConcurrentHashMap<ColumnKey, CompoundTag>()
    private val version = ChunkNbt.version(net.minecraft.nbt.NbtUtils.addCurrentDataVersion(CompoundTag()))

    fun isOld(tag: CompoundTag): Boolean = ChunkNbt.version(tag) != version

    fun install() = RegionHooks.install(root, this)

    override fun accepts(folder: String) = HostRecorder.isChunks(folder)

    override fun store(folder: String, x: Int, z: Int, tag: CompoundTag?): CompoundTag? {
        if (tag == null || !ChunkNbt.isFull(tag)) return tag
        val key = ColumnKey(folder, x, z)
        // The host has not touched it: it stays as it was, and Minecraft converts all of it some day.
        if (columns[key] == null) old[key]?.let { return it }
        return merged(key, tag).also { stored[key] = ChunkNbt.split(it) }
    }

    /**
     * Entities, block entities and the data of mods stay out of this world: nothing here uses them, and mods would
     * start working with things that belong to a game that is not running.
     */
    override fun load(folder: String, x: Int, z: Int, tag: CompoundTag): CompoundTag? {
        if (!HostRecorder.isChunks(folder)) return null
        if (!ChunkNbt.isFull(tag)) return tag
        val (visible, rest) = ChunkNbt.strip(tag)
        val key = ColumnKey(folder, x, z)
        if (isOld(tag)) old[key] = tag else {
            old.remove(key)
            hidden[key] = rest
        }
        return visible
    }

    fun merged(key: ColumnKey, own: CompoundTag): CompoundTag {
        val rest = columns[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it.rest)) } ?: hidden[key]
        val changed = biomes[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        val light = lights[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        if (rest == null && changed == null && light == null) return own
        return ChunkNbt.merge(own, rest ?: ChunkNbt.strip(own).second, changed, light)
    }
}

/**
 * The successor's copy of the world: a server that never ticks and that nobody joins. It repeats the host's world
 * generation, writes its block changes and stores everything else exactly as the host did. All on the thread that
 * calls [step], except the hooks that Minecraft runs on its own threads.
 */
class ShadowWorld(
    private val server: MinecraftServer,
    private val root: Path,
    private val store: ShadowStore,
    private val ask: (ByteArray) -> Unit,
) {
    private class Gen(val message: GenMessage, val level: ServerLevel) {
        var waiting = 0
        val followers = ArrayList<Gen>()
        var future: CompletableFuture<*>? = null
        var done = false
        var next = 0 // literals already used
        val full = CompletableFuture<List<GenTrace.Segment>?>()
    }

    private data class Spot(val folder: String, val x: Int, val z: Int)

    private val levels: Map<String, ServerLevel> = server.allLevels.associateBy { HostRecorder.regionFolder(root, it) }

    // Written by [step]'s thread, read by the hooks.
    private val active = ConcurrentHashMap<Spot, Gen>()

    private val latest = HashMap<Spot, Gen>()
    private val ready = ArrayDeque<Gen>()
    private val running = ArrayList<Gen>()
    private var unfinished = 0

    private val waitingOps = LinkedHashMap<ColumnKey, HashMap<Int, SectionOps>>()
    private val loading = HashMap<ColumnKey, CompletableFuture<*>>()
    private val toCheck = LinkedHashSet<ColumnKey>()
    private val dirty = LinkedHashMap<ColumnKey, LevelChunk>()
    private val asked = HashMap<ColumnKey, Int>()

    /** Different chunks whose blocks the host has not sent yet. */
    private val answers = HashSet<ColumnKey>()
    private var lastTick = 0L
    private var lastSave = System.nanoTime()

    /** Nothing left to apply or to compare. */
    val idle: Boolean get() = backlog == 0 && toCheck.isEmpty() && answers.isEmpty()

    /** Decorations and columns still to be done. */
    val backlog: Int get() = unfinished + waitingOps.size

    // ------------------------------------------------------------------ hooks

    private val generation = object : GenHooks.Listener {
        override fun begin(level: ServerLevel, x: Int, z: Int): GenTrace.Expected? {
            val folder = levels.entries.firstOrNull { it.value === level }?.key ?: return null
            val gen = active[Spot(folder, x, z)] ?: return null
            return object : GenTrace.Expected {
                override fun lights() = gen.message.lights
                override fun hash() = gen.message.hash
                override fun literal(kind: String): GenTrace.Segment? {
                    val i = (gen.next until gen.message.literals.size).firstOrNull { gen.message.literals[it].name() == kind } ?: return null
                    gen.next = i + 1
                    return gen.message.literals[i]
                }

                override fun full(): List<GenTrace.Segment>? {
                    ask(ByteOut().u8(Msg.NEED_GEN).utf(folder).zig(x).zig(z).toByteArray())
                    // Its neighbours cannot start until this one is right, so a worker thread waits here.
                    return try {
                        gen.full.get(15, TimeUnit.SECONDS)
                    } catch (_: java.util.concurrent.TimeoutException) {
                        null
                    }
                }

                override fun different(kind: String) = ask(ByteOut().u8(Msg.KIND).utf(kind).toByteArray())
            }
        }

        override fun end(level: ServerLevel, x: Int, z: Int, trace: GenTrace) {}
    }

    fun open() = GenHooks.install(server, generation)

    // ------------------------------------------------------------------ what the host sends

    fun gen(m: GenMessage) {
        val level = levels[m.dimension] ?: throw WireException("Unknown dimension ${m.dimension}")
        val gen = Gen(m, level)
        for (dx in -2..2) for (dz in -2..2) {
            val before = latest[Spot(m.dimension, m.x + dx, m.z + dz)] ?: continue
            if (before.done) continue
            before.followers.add(gen)
            gen.waiting++
        }
        latest[Spot(m.dimension, m.x, m.z)] = gen
        active[Spot(m.dimension, m.x, m.z)] = gen
        unfinished++
        if (gen.waiting == 0) ready.add(gen)
    }

    fun genFull(full: HostDecoder.Full) {
        active[Spot(full.dimension, full.x, full.z)]?.full?.complete(full.segments)
    }

    private var marking = false

    /** The host has forgotten its worldgen heights at this point of the order, so everything before has to be done. */
    fun mark(): Boolean {
        marking = unfinished > 0
        if (!marking) GenHooks.heights(server)?.clear()
        return !marking
    }

    fun ops(sections: Map<SectionKey, SectionOps>) {
        for ((key, ops) in sections) {
            waitingOps.getOrPut(ColumnKey(key.folder, key.x, key.z)) { HashMap() }.getOrPut(key.y) { SectionOps() }.putAll(ops)
        }
    }

    fun biomes(key: ColumnKey, data: ByteArray) {
        store.biomes[key] = data
        toCheck.add(key)
    }

    fun lights(key: ColumnKey, data: ByteArray) {
        val old = store.lights[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        store.lights[key] = ReplicaLog.deflate(ChunkNbt.toBytes(ChunkNbt.mergeLights(old, ChunkNbt.fromBytes(data))))
        toCheck.add(key)
    }

    /** A column as the host stored it. */
    /** Nothing is left in a column of entities, for example because the only one has gone somewhere else. */
    fun deleted(key: ColumnKey) {
        if (HostRecorder.isChunks(key.folder)) return
        RegionHooks.workers(root)[key.folder]?.let { w -> RegionHooks.direct { RegionHooks.delete(w, ChunkPos(key.x, key.z)) } }
    }

    fun column(key: ColumnKey, value: ByteArray) {
        if (!HostRecorder.isChunks(key.folder)) {
            val worker = RegionHooks.workers(root)[key.folder]
                ?: throw WireException("Nothing stores ${key.folder} here")
            val tag = ChunkNbt.fromBytes(value)
            RegionHooks.direct { worker.store(ChunkPos(key.x, key.z), tag) }
            return
        }
        val input = ByteIn(value)
        store.columns[key] = ShadowStore.Column(input.long8(), input.long8(), ReplicaLog.deflate(input.rest()))
        toCheck.add(key)
        answers.remove(key)
    }

    // ------------------------------------------------------------------ work

    /** Does a slice of the pending work. True when there was something to do. */
    fun step(): Boolean {
        var progress = generate()
        progress = applyOps() || progress
        progress = check() || progress
        unload()
        // Without ticks the server postpones its tasks for ever, except while it waits for something.
        server.managedBlock { server.pendingTasksCount == 0 }
        for (l in levels.values) while (l.chunkSource.pollTask()) progress = true
        if (System.nanoTime() - lastSave > 20_000_000_000L && light == null) save()
        return progress
    }

    /**
     * A tick of the chunk source lets go of every chunk loaded since the last one. If that happened while light is
     * still on its way from a new chunk to its neighbours they would be saved without it. So from time to time nothing
     * new is started, what is running ends, the light settles, and only then the chunks go.
     */
    private fun unload() {
        val waiting = light
        if (waiting != null) {
            for (l in levels.values) l.chunkSource.lightEngine.tryScheduleUpdate()
            if (!waiting.isDone) return
            for (l in levels.values) while (l.chunkSource.pollTask()) Unit // marks the chunks whose light has changed
            SkippedChunks.save(server)
            for (l in levels.values) l.chunkSource.tick({ true }, false)
            light = null
            draining = false
            lastTick = System.nanoTime()
        } else if (draining) {
            if (running.isEmpty() && loading.values.all { it.isDone }) light = settledLight()
        } else if (System.nanoTime() - lastTick > 1_000_000_000L) {
            draining = true
        }
    }

    private fun settledLight(): CompletableFuture<*> = CompletableFuture.allOf(
        *levels.values.map { settled(it.chunkSource.lightEngine) }.toTypedArray(),
    )

    private fun settled(engine: net.minecraft.server.level.ThreadedLevelLightEngine): CompletableFuture<*> {
        //? if >=1.20.2 {
        return engine.waitForPendingTasks(0, 0)
        //?} else {
        /*// A marker comes before the light of its own round is spread, so the second one is behind all that was waiting.
        val first = LightMarker()
        engine.setLightEnabled(first, false)
        return first.reached.thenCompose {
            val second = LightMarker()
            engine.setLightEnabled(second, false)
            engine.tryScheduleUpdate()
            second.reached
        }
        *///?}
    }

    private fun request(level: ServerLevel, x: Int, z: Int, status: ChunkStatus): CompletableFuture<*> =
        (level.chunkSource as ServerChunkCacheAccessor).`permalan$request`(x, z, status, true)

    private var draining = false
    private var light: CompletableFuture<*>? = null

    private fun generate(): Boolean {
        var progress = false
        while (!draining && running.size < WINDOW) {
            val gen = ready.removeFirstOrNull() ?: break
            gen.future = request(gen.level, gen.message.x, gen.message.z, ChunkStatus.FEATURES)
            running.add(gen)
            progress = true
        }
        val it = running.iterator()
        val again = ArrayList<Gen>()
        while (it.hasNext()) {
            val gen = it.next()
            if (gen.future?.isDone != true) continue
            it.remove()
            progress = true
            if (gen.level.chunkSource.getChunk(gen.message.x, gen.message.z, ChunkStatus.FEATURES, false) == null) {
                again.add(gen) // its ticket ran out first
                continue
            }
            gen.done = true
            unfinished--
            val spot = Spot(gen.message.dimension, gen.message.x, gen.message.z)
            active.remove(spot, gen)
            latest.remove(spot, gen)
            for (f in gen.followers) if (--f.waiting == 0) ready.add(f)
        }
        ready.addAll(0, again)
        return progress
    }

    /** A chunk can only be finished here once everything the host decorated around it before is done. */
    private fun generationPending(key: ColumnKey): Boolean {
        if (unfinished == 0) return false
        for (dx in -2..2) for (dz in -2..2) if (latest.containsKey(Spot(key.folder, key.x + dx, key.z + dz))) return true
        return false
    }

    private fun applyOps(): Boolean {
        var progress = false
        val it = waitingOps.entries.iterator()
        while (it.hasNext()) {
            val (key, sections) = it.next()
            val level = levels[key.folder] ?: throw WireException("Unknown dimension ${key.folder}")
            val chunk = level.chunkSource.getChunkNow(key.x, key.z)
            if (chunk == null) {
                if (draining || loading[key]?.isDone == false || loading.size >= WINDOW || generationPending(key)) continue
                loading[key] = request(level, key.x, key.z, ChunkStatus.FULL)
                continue
            }
            loading.remove(key)
            for ((y, ops) in sections) for ((at, state) in ops) set(level, chunk, y, at, state)
            touched(key, chunk)
            it.remove()
            progress = true
        }
        loading.values.removeIf { it.isDone }
        return progress
    }

    private val cursor = BlockPos.MutableBlockPos()

    private fun set(level: ServerLevel, chunk: LevelChunk, sectionY: Int, at: Int, state: net.minecraft.world.level.block.state.BlockState) {
        val index = chunk.getSectionIndexFromSectionY(sectionY)
        val section = chunk.sections.getOrNull(index) ?: throw WireException("Section $sectionY outside the world")
        val x = at and 15
        val z = at shr 4 and 15
        val y = (sectionY shl 4) + (at shr 8)
        val empty = section.hasOnlyAir()
        if (section.setBlockState(x, at shr 8, z, state, false) === state) return
        for (type in HEIGHTS) chunk.getOrCreateHeightmapUnprimed(type).update(x, y, z, state)
        cursor.set(chunk.pos.minBlockX + x, y, chunk.pos.minBlockZ + z)
        val light = level.chunkSource.lightEngine
        if (empty != section.hasOnlyAir()) light.updateSectionStatus(cursor, section.hasOnlyAir())
        chunk.skyLightSources.update(chunk, x, y, z)
        light.checkBlock(cursor.immutable())
    }

    /** Puts the host's data in columns that this world has no reason to store again, and compares the hashes. */
    private fun check(): Boolean {
        val it = toCheck.iterator()
        var budget = 32
        while (it.hasNext() && budget > 0) {
            val key = it.next()
            if (waitingOps.containsKey(key) || generationPending(key)) continue
            budget--
            it.remove()
            val level = levels[key.folder] ?: throw WireException("Unknown dimension ${key.folder}")
            val chunk = level.chunkSource.getChunkNow(key.x, key.z)
            if (chunk != null) {
                touched(key, chunk)
                continue
            }
            val worker = RegionHooks.workers(root).getValue(key.folder)
            val pos = ChunkPos(key.x, key.z)
            val own = RegionHooks.direct { worker.loadAsync(pos) }.join().orElse(null)
            if (own == null || !ChunkNbt.isFull(own)) {
                // Finished on the host and not here: have it generated to the end.
                waitingOps.getOrPut(key) { HashMap() }
                continue
            }
            if (store.isOld(own)) {
                // Minecraft has to convert it first: loaded and stored again.
                waitingOps.getOrPut(key) { HashMap() }
                continue
            }
            val tag = store.merged(key, own)
            RegionHooks.direct { worker.store(pos, tag) }
            store.stored[key] = ChunkNbt.split(tag)
        }
        return budget < 32
    }

    private fun touched(key: ColumnKey, chunk: LevelChunk) {
        //? if >=1.21.2 {
        /*chunk.markUnsaved()
        *///?} else
        chunk.setUnsaved(true)
        store.stored.remove(key)
        dirty[key] = chunk
    }

    /**
     * Not left to Minecraft, which skips chunks that no player can reach, and here that is all of them. The light of
     * the changed blocks is computed on another thread and has to be finished first.
     */
    private fun save() {
        lastSave = System.nanoTime()
        val settled = settledLight()
        server.managedBlock {
            for (l in levels.values) l.chunkSource.lightEngine.tryScheduleUpdate()
            settled.isDone
        }
        for (l in levels.values) while (l.chunkSource.pollTask()) Unit // chunks whose light has changed are marked here
        for ((key, chunk) in dirty) (levels.getValue(key.folder).chunkSource.chunkMap as ChunkMapAccessor).`permalan$save`(chunk)
        dirty.clear()
        SkippedChunks.save(server) // neighbours whose light has changed
    }

    // ------------------------------------------------------------------ end

    /**
     * Once nothing is pending: stores all and asks again for every chunk that is not the same as on the host.
     * Returns how many are still different; 0 = this world is the host's world. A [rehearsal] corrects what is
     * different by now, so that little is left for the end, while the host goes on changing things.
     */
    fun verify(rehearsal: Boolean = false): Int {
        check(idle) { "Not everything has been applied yet" }
        save()
        for (w in RegionHooks.workers(root).values) w.synchronize(false).join()
        var bad = 0
        for ((key, column) in store.columns) {
            val mine = store.stored[key]
            if (mine != null && mine.hash == column.hash && mine.light == column.light) {
                asked.remove(key)
                continue
            }
            bad++
            if (mine == null) {
                toCheck.add(key)
                continue
            }
            if (!rehearsal && asked.merge(key, 1, Int::plus)!! > 3) {
                if (mine.hash != column.hash) throw WireException("Chunk $key stays different")
                PermaLan.LOG.warn("Replica: light of chunk {} stays different", key)
                bad--
                continue
            }
            val out = ByteOut().u8(Msg.NEED_CHUNK).utf(key.toString()).long8(mine.biomes).varInt(mine.sections.size)
            for ((y, h) in mine.sections) out.zig(y).long8(h)
            out.varInt(mine.lights.size)
            for ((y, h) in mine.lights) out.zig(y).long8(h)
            ask(out.toByteArray())
            answers.add(key)
        }
        if (bad > 0) PermaLan.LOG.info("Replica: {} of {} chunks to correct", bad, store.columns.size)
        return bad
    }

    fun close() {
        active.values.forEach { it.full.complete(null) } // nobody waits for the host any more
        for (l in levels.values) l.close()
        GenHooks.remove(server)
        RegionHooks.remove(root)
    }

    init {
        PermaLan.LOG.info("Replica: shadow world open with {} dimensions", levels.size)
    }

    companion object {
        private const val WINDOW = 128
        private val HEIGHTS = listOf(
            Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.WORLD_SURFACE,
        )
    }
}
