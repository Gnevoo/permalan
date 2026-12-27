// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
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
class ShadowStore(
    private val root: Path,
    private val version: Int = ChunkNbt.version(net.minecraft.nbt.NbtUtils.addCurrentDataVersion(CompoundTag())),
) : RegionHooks.Sink {
    /** The host's stored chunk: hashes of its blocks and light, and everything else. */
    class Column(val hash: Long, val light: Long, val rest: ByteArray)

    val columns = ConcurrentHashMap<ColumnKey, Column>()
    val biomes = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** Block entities that are newer than [columns], by their position. */
    val blocks = ConcurrentHashMap<ColumnKey, ConcurrentHashMap<String, ByteArray>>()

    /** The host's light, where this world has come to another result. */
    val lights = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** What this world has stored of each chunk, to compare. */
    val stored = ConcurrentHashMap<ColumnKey, ChunkNbt.Column>()

    /** Chunks this world has loaded, as they were on the disk. Compressed: all of a long game stays here. */
    private val loaded = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** Where the host's changes have been written. */
    private val changed: MutableSet<ColumnKey> = ConcurrentHashMap.newKeySet()

    /** Minecraft's own conversion of a chunk of an earlier version: dimension folder and chunk. */
    @Volatile
    var convert: (String, CompoundTag) -> CompoundTag = { folder, _ -> throw WireException("Nothing converts the chunks of $folder yet") }

    fun isOld(tag: CompoundTag): Boolean = ChunkNbt.version(tag) != version

    /** Of the chunks in [loaded] that were of an earlier version and have changes: all but what this world does itself. */
    private val converted = ConcurrentHashMap<ColumnKey, ByteArray>()

    /** What [loaded] has of [key] besides what [own] has, in the form of this version. */
    private fun restOfLoaded(key: ColumnKey, own: CompoundTag): CompoundTag? {
        converted[key]?.let { return ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        val tag = ChunkNbt.fromBytes(ReplicaLog.inflate(loaded[key] ?: return null))
        if (!isOld(tag)) return ChunkNbt.strip(tag).second
        val now = convert(key.folder, tag)
        if (isOld(now)) throw WireException("Chunk $key stays in version ${ChunkNbt.version(now)}")
        return ChunkNbt.restOfConverted(now, own).also { converted[key] = ReplicaLog.deflate(ChunkNbt.toBytes(it)) }
    }

    fun install() = RegionHooks.install(root, this)

    /** This world has something new to store in [key], and what it had stored no longer counts. */
    fun touched(key: ColumnKey) {
        changed.add(key)
        stored.remove(key)
    }

    override fun accepts(folder: String) = HostRecorder.isChunks(folder)

    override fun store(folder: String, x: Int, z: Int, tag: CompoundTag?, moment: Long): CompoundTag? {
        if (tag == null || !ChunkNbt.isFull(tag)) return tag
        val key = ColumnKey(folder, x, z)
        if (columns[key] == null) loaded[key]?.let {
            val before = ChunkNbt.fromBytes(ReplicaLog.inflate(it))
            // The host has not stored it: it stays as it was, also the light, which nobody would compare. One of an
            // earlier version is converted when the host does it, or here as soon as it has changes of the host: if
            // the host is lost before it stores the chunk nobody else has them.
            if (key !in changed && (stored[key] == null || isOld(before))) return before
        }
        return merged(key, tag).also { stored[key] = ChunkNbt.split(it).bare() }
    }

    /**
     * Entities, block entities and the data of mods stay out of this world: nothing here uses them, and mods would
     * start working with things that belong to a game that is not running.
     */
    override fun load(folder: String, x: Int, z: Int, tag: CompoundTag): CompoundTag? {
        if (!HostRecorder.isChunks(folder)) return null
        if (!ChunkNbt.isFull(tag)) return tag
        loaded[ColumnKey(folder, x, z)] = ReplicaLog.deflate(ChunkNbt.toBytes(tag))
        return ChunkNbt.strip(tag).first
    }

    fun merged(key: ColumnKey, own: CompoundTag): CompoundTag {
        val rest = columns[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it.rest)) }
            ?: restOfLoaded(key, own)
        val changed = biomes[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        val light = lights[key]?.let { ChunkNbt.fromBytes(ReplicaLog.inflate(it)) }
        val newer = blocks[key]?.mapValues { ChunkNbt.fromBytes(it.value) }
        if (rest == null && changed == null && light == null && newer == null) return own
        val all = rest ?: ChunkNbt.strip(own).second
        if (newer != null) ChunkNbt.putBlockEntities(all, newer)
        return ChunkNbt.merge(own, all, changed, light).also(ChunkNbt::dropInAir)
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

    /**
     * The bare terrain that the next decorations need. They have to wait for each other, one core's work; the terrain does
     * not, so it is computed ahead on several.
     */
    private val terrain = ArrayDeque<Spot>()
    private val asSoon = HashSet<Spot>()
    private val coming = ArrayList<CompletableFuture<*>>()

    /** Somebody is waiting: with all the computer has. */
    @Volatile
    var hurry = false

    private val latest = HashMap<Spot, Gen>()
    private val ready = ArrayDeque<Gen>()
    private val running = ArrayList<Gen>()
    private var unfinished = 0

    private val waitingOps = LinkedHashMap<ColumnKey, HashMap<Int, SectionOps>>()
    private val loading = HashMap<ColumnKey, CompletableFuture<*>>()
    private val toCheck = LinkedHashSet<ColumnKey>()
    private val dirty = LinkedHashMap<ColumnKey, LevelChunk>()
    private val asked = HashMap<ColumnKey, Int>()

    private data class Difference(val hash: Long, val light: Long, val ownHash: Long, val ownLight: Long)

    /** What the host has already been asked about while they all still play. */
    private val differences = HashMap<ColumnKey, Difference>()

    /** Different chunks whose blocks the host has not sent yet. */
    private val answers = HashSet<ColumnKey>()

    /** Chunks changed after the host has last sent their hash. */
    private val newer = HashSet<ColumnKey>()

    /**
     * New land that has not been the same as the host's yet. Around a player something changes in it all the time, and
     * waiting for a quiet moment to compare it would mean never.
     */
    private val unproven = HashSet<ColumnKey>()
    private var lastTick = System.nanoTime()

    /** Nothing left to apply or to compare. */
    val idle: Boolean get() = backlog == 0 && coming.isEmpty() && toCheck.isEmpty() && (alone || answers.isEmpty())

    /** For the log. */
    fun pending(): String = "${running.size}+${unfinished - running.size} decorations (${running.firstOrNull()?.message?.let { "${it.x} ${it.z}" }}), " +
        "$decorated done, terrain ${coming.size}+${terrain.size}, ${waitingOps.size} columns (${loading.size} loading, ${waitingOps.keys.firstOrNull()}), ${toCheck.size} to compare, " +
        "${answers.size} answers of the host (${answers.firstOrNull()})" +
        ", $unloads times let go in ${unloading.joinToString("+")} ms" + if (light != null) ", light" else if (draining) ", draining" else ""

    /** Decorations and columns still to be done. */
    val backlog: Int get() = unfinished + waitingOps.size

    /** The same with the terrain, which comes first: whoever waits for this copy sees that it gets on. */
    val behind: Int get() = backlog + terrain.size + coming.size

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
                    if (alone) return null
                    ask(ByteOut().u8(Msg.NEED_GEN).utf(folder).zig(x).zig(z).toByteArray())
                    // Its neighbours cannot start until this one is right, so a worker thread waits here.
                    return try {
                        gen.full.get(15, TimeUnit.SECONDS)
                    } catch (_: java.util.concurrent.TimeoutException) {
                        PermaLan.LOG.warn("Replica: the host does not say how it decorated {} {} {}", folder, x, z)
                        null
                    }
                }

                override fun different(kind: String) = ask(ByteOut().u8(Msg.KIND).utf(kind).toByteArray())
            }
        }

        override fun end(level: ServerLevel, x: Int, z: Int, trace: GenTrace) {}
    }

    fun open() {
        GenHooks.repeating = true
        GenHooks.install(server, generation)
    }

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
        if (terrain.isEmpty() && asSoon.size > MANY) asSoon.clear()
        for (dx in -1..1) for (dz in -1..1) Spot(m.dimension, m.x + dx, m.z + dz).let { if (asSoon.add(it)) terrain.add(it) }
    }

    fun genFull(full: HostDecoder.Full) {
        active[Spot(full.dimension, full.x, full.z)]?.full?.complete(full.segments)
    }

    @Volatile
    private var alone = false

    /** Nobody answers any more: what this world has come to by itself has to do. Any thread. */
    fun alone() {
        alone = true
        hurry = true
        active.values.forEach { it.full.complete(null) }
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
            newer.add(ColumnKey(key.folder, key.x, key.z))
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

    /** Columns with block entities that this world has not stored yet. */
    private val unsettled = HashSet<ColumnKey>()

    fun block(key: ColumnKey, at: String, value: ByteArray) {
        store.blocks.getOrPut(key) { ConcurrentHashMap() }[at] = value
        unsettled.add(key)
    }

    /** They change all the time, so they are stored when it matters. True when there is something to do for that. */
    fun settle(): Boolean = toCheck.addAll(unsettled).also { unsettled.clear() }

    /** Nothing is left in a column of entities, for example because the only one has gone somewhere else. */
    fun deleted(key: ColumnKey) {
        if (HostRecorder.isChunks(key.folder)) return
        RegionHooks.workers(root)[key.folder]?.let { w -> RegionHooks.direct { RegionHooks.delete(w, ChunkPos(key.x, key.z)) } }
    }

    /** A column as the host stored it. */
    fun column(key: ColumnKey, value: ByteArray) {
        if (!HostRecorder.isChunks(key.folder)) {
            val worker = RegionHooks.workers(root)[key.folder]
                ?: throw WireException("Nothing stores ${key.folder} here")
            val tag = ChunkNbt.fromBytes(value)
            RegionHooks.direct { worker.store(ChunkPos(key.x, key.z), tag) }
            return
        }
        val input = ByteIn(value)
        newer.remove(key)
        store.blocks.remove(key)
        unsettled.remove(key)
        store.columns[key] = ShadowStore.Column(input.long8(), input.long8(), ReplicaLog.deflate(input.rest()))
        toCheck.add(key)
        if (answers.remove(key)) unproven.remove(key)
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
        return progress
    }

    /**
     * A tick of the chunk source lets go of every chunk loaded since the last one. If that happened while light is
     * still on its way from a new chunk to its neighbours they would be saved without it. So from time to time nothing
     * new is started, what is running ends, the light settles, and only then the chunks go. Not too often: the next
     * ones need most of them again.
     */
    private fun unload() {
        val waiting = light
        if (waiting != null) {
            for (l in levels.values) l.chunkSource.lightEngine.tryScheduleUpdate()
            if (!waiting.isDone) return
            for (l in levels.values) while (l.chunkSource.pollTask()) Unit // marks the chunks whose light has changed
            val lit = System.nanoTime()
            store()
            SkippedChunks.save(server, still = true)
            for (l in levels.values) l.chunkSource.tick({ true }, false)
            light = null
            draining = false
            lastTick = System.nanoTime()
            held = 0
            unloads++
            resting = pause
            for ((i, t) in longArrayOf(lightAt - drainedAt, lit - lightAt, lastTick - lit).withIndex()) unloading[i] += t / 1_000_000
        } else if (draining) {
            if (running.isEmpty() && (loading.values + coming).all { it.isDone }) {
                light = Light.settled(server)
                lightAt = System.nanoTime()
            }
        } else if (resting) {
            return
        } else if (pause || held > HELD || System.nanoTime() - lastTick > if (backlog == 0) HOLD_NANOS else 3 * HOLD_NANOS) {
            draining = true
            drainedAt = System.nanoTime()
        }
    }

    private fun request(level: ServerLevel, x: Int, z: Int, status: ChunkStatus): CompletableFuture<*> =
        (level.chunkSource as ServerChunkCacheAccessor).`permalan$request`(x, z, status, true)

    private var draining = false
    private var drainedAt = 0L

    /** Starts nothing new although there is a lot to do, until this is false again. */
    var pause = false
        set(value) {
            field = value
            if (!value) resting = false
        }

    /** What was running when [pause] was set has ended. */
    var resting = false
        private set

    private val holding: Boolean get() = draining || resting

    /** Chunks finished or loaded since they have last been let go. */
    private var held = 0
    private var decorated = 0
    private var unloads = 0

    /** Milliseconds: ending what was running, light, storing. */
    private val unloading = LongArray(3)
    private var lightAt = 0L
    private var light: CompletableFuture<*>? = null

    private fun generate(): Boolean {
        var progress = coming.removeIf { it.isDone }
        while (!holding && coming.size < if (hurry) WINDOW else AHEAD) {
            val spot = terrain.removeFirstOrNull() ?: break
            coming.add(request(levels.getValue(spot.folder), spot.x, spot.z, TERRAIN))
            progress = true
        }
        while (!holding && running.size < WINDOW) {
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
            unproven.add(ColumnKey(gen.message.dimension, gen.message.x, gen.message.z))
            decorated++
            held++
            unfinished--
            val spot = Spot(gen.message.dimension, gen.message.x, gen.message.z)
            active.remove(spot, gen)
            latest.remove(spot, gen)
            for (f in gen.followers) if (--f.waiting == 0) ready.add(f)
        }
        ready.addAll(0, again)
        if (unfinished == 0 && terrain.isNotEmpty()) {
            asSoon.removeAll(terrain.toSet())
            terrain.clear()
        }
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
                if (holding || loading[key]?.isDone == false || loading.size >= WINDOW || generationPending(key)) continue
                loading[key] = request(level, key.x, key.z, ChunkStatus.FULL)
                continue
            }
            if (loading.remove(key) != null) held++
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
        @Suppress("USELESS_CAST") // ScalableLux keeps none
        (chunk.skyLightSources as net.minecraft.world.level.lighting.ChunkSkyLightSources?)?.update(chunk, x, y, z)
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
            store.stored[key] = ChunkNbt.split(tag).bare()
        }
        return budget < 32
    }

    private fun touched(key: ColumnKey, chunk: LevelChunk) {
        //? if >=1.21.2 {
        /*chunk.markUnsaved()
        *///?} else
        chunk.setUnsaved(true)
        store.touched(key)
        dirty[key] = chunk
    }

    /**
     * Not left to Minecraft, which skips chunks that no player can reach, and here that is all of them. The light of
     * the changed blocks is computed on another thread and has to be finished first.
     */
    private fun save() {
        Light.settle(server)
        store()
        SkippedChunks.save(server) // neighbours whose light has changed
    }

    private fun store() {
        for ((key, chunk) in dirty) (levels.getValue(key.folder).chunkSource.chunkMap as ChunkMapAccessor).`permalan$save`(chunk)
        dirty.clear()
    }

    // ------------------------------------------------------------------ end

    /**
     * Once nothing is pending: stores all and asks again for every chunk that is not the same as on the host.
     * Returns how many are still different; 0 = this world is the host's world. A [rehearsal] corrects what is
     * different by now, so that little is left for the end, while the host goes on changing things.
     */
    fun verify(rehearsal: Boolean = false, quiet: Boolean = false): Int {
        check(idle) { "Not everything has been applied yet" }
        save()
        for (w in RegionHooks.workers(root).values) w.synchronize(false).join()
        var bad = 0
        var different = 0
        for ((key, column) in store.columns) {
            val mine = store.stored[key]
            if (mine != null && mine.hash == column.hash && mine.light == column.light) {
                asked.remove(key)
                differences.remove(key)
                unproven.remove(key)
                continue
            }
            if (rehearsal && key in newer && key !in unproven) continue
            bad++
            if (mine == null) {
                toCheck.add(key)
                continue
            }
            if (alone) {
                bad--
                if (mine.hash != column.hash && (key !in newer || key in unproven)) different++
                continue
            }
            if (!rehearsal && asked.merge(key, 1, Int::plus)!! > 3) {
                if (mine.hash != column.hash) throw WireException("Chunk $key stays different")
                PermaLan.LOG.warn("Replica: light of chunk {} stays different", key)
                bad--
                continue
            }
            // What the host has not stored yet makes the difference, or its light has not settled: the same answer again.
            val state = Difference(column.hash, column.light, mine.hash, mine.light)
            if (quiet && differences.put(key, state) == state) continue
            val out = ByteOut().u8(Msg.NEED_CHUNK).utf(key.toString()).long8(mine.biomes).varInt(mine.sections.size)
            for ((y, h) in mine.sections) out.zig(y).long8(h)
            out.varInt(mine.lights.size)
            for ((y, h) in mine.lights) out.zig(y).long8(h)
            ask(out.toByteArray())
            answers.add(key)
        }
        if (bad > 0 && !quiet) PermaLan.LOG.info("Replica: {} of {} chunks to correct", bad, store.columns.size)
        if (different > 0) PermaLan.LOG.warn("Replica: {} of {} chunks could not be compared to the end", different, store.columns.size)
        return bad
    }

    fun close() {
        active.values.forEach { it.full.complete(null) } // nobody waits for the host any more
        val workers = RegionHooks.workers(root).values
        for (l in levels.values) try {
            l.close()
        } catch (e: Exception) {
            // The chunks are closed first. What is left are the files of the creatures, written by us.
            PermaLan.LOG.warn("Replica: a mod did not let a dimension close: {}", e.toString())
        }
        for (w in workers) runCatching { w.close() } // once more does nothing
        GenHooks.remove(server)
        GenHooks.repeating = false
        dev.permalan.compat.WorldgenAtStart.ended(server)
        RegionHooks.remove(root)
    }

    init {
        store.convert = { folder, tag -> (levels.getValue(folder).chunkSource.chunkMap as ChunkMapAccessor).`permalan$convert`(tag) }
        PermaLan.LOG.info("Replica: shadow world open with {} dimensions", levels.size)
    }

    companion object {
        private const val WINDOW = 128
        private const val HELD = 400
        private const val HOLD_NANOS = 10_000_000_000L
        private const val MANY = 20_000

        /** The player whose computer this is goes on playing meanwhile. */
        private val AHEAD = maxOf(4, Runtime.getRuntime().availableProcessors() / 3)
        private val TERRAIN: ChunkStatus =
            //? if >=26.3 {
            /*ChunkStatus.TERRAIN
            *///?} else
            ChunkStatus.CARVERS
        private val HEIGHTS = listOf(
            Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.WORLD_SURFACE,
        )
    }
}
