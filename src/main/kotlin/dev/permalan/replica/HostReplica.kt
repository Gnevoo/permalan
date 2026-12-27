// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import java.nio.charset.StandardCharsets
import net.minecraft.nbt.CompoundTag

/** What the host can look up in its own world for a successor that asks. Called on the replica thread. */
interface HostWorld {
    /** Calls [then] with the column as it is stored, on the replica thread and as soon as it is known. Never when it is not stored. */
    fun readColumn(key: ColumnKey, then: (CompoundTag) -> Unit)

    /** All the blocks of a section. */
    fun section(chunk: CompoundTag, y: Int): SectionOps?

    /** The blobs that are newer than the stored column. */
    fun newer(key: ColumnKey): Map<String, ByteArray> = emptyMap()
}

/** Sends one successor all it needs. One thread only (the one of [ReplicaLog]). */
class HostReplica(private val log: ReplicaLog, private val world: HostWorld, private val transmit: (ByteArray) -> Unit) {
    private val encoder = HostEncoder()

    private fun send(message: ByteArray) = transmit(zipMessage(message))

    private val blobs = BlobSender(DICTIONARY)

    /** False while the successor is still getting the base copy: the log keeps what it is missing. */
    var live = false
        private set

    fun begin(head: String) {
        log.pinned = head
        live = false
    }

    /** The successor has the copy [head] open: everything since then, and from now on each change. */
    fun baseReady(head: String): Boolean {
        val epochs = log.since(head) ?: return false
        epochs.forEachIndexed { i, e ->
            if (i > 0) send(ByteOut().u8(Msg.MARK).toByteArray())
            e.gen.forEach { send(encoder.gen(it.message(log.literalKinds))) }
        }
        val ops = LinkedHashMap<SectionKey, SectionOps>()
        for (e in epochs) for ((key, more) in e.ops) ops.getOrPut(key) { SectionOps() }.putAll(more)
        live = true
        ops(ops)
        val last = LinkedHashMap<String, ByteArray?>()
        for (e in epochs) last.putAll(e.blobs)
        for ((key, value) in last) blob(key, value?.let(ReplicaLog::inflate))
        log.pinned = null
        log.prune()
        return true
    }

    fun gen(record: GenRecord) {
        if (live) send(encoder.gen(record.message(log.literalKinds)))
    }

    fun mark() {
        if (live) send(ByteOut().u8(Msg.MARK).toByteArray())
    }

    fun point() {
        if (live) send(ByteOut().u8(Msg.POINT).toByteArray())
    }

    fun committed(head: String) {
        if (live) send(ByteOut().u8(Msg.HEAD).utf(head).toByteArray())
    }

    fun ops(changes: Map<SectionKey, SectionOps>) {
        if (!live || changes.isEmpty()) return
        for (part in changes.entries.chunked(512)) send(encoder.ops(part.associate { it.key to it.value }))
    }

    /** False when the successor has it already and nothing is sent. */
    fun blob(key: String, value: ByteArray?): Boolean {
        if (!live) return true
        if (value == null) {
            blobs.forget(key)
            send(ByteOut().u8(Msg.DELETED).utf(key).toByteArray())
            return true
        }
        val change = blobs.encode(key, value) ?: return false
        send(ByteOut(change.size + 1).u8(Msg.BLOB).raw(change).toByteArray())
        return true
    }

    fun forget(key: String) {
        blobs.forget(key)
    }

    /** Sends it even if it has been sent before: the successor has replaced it by something older since then. */
    fun again(key: String, value: ByteArray) {
        blobs.forget(key)
        blob(key, value)
    }

    /** Requests of the successor. False when the message is not one of them. */
    fun onMessage(type: Int, input: ByteIn): Boolean {
        when (type) {
            Msg.NEED_GEN -> needGen(input.utf(), input.zig(), input.zig())
            Msg.KIND -> literalKind(input.utf())
            Msg.NEED_BLOB -> input.utf().let { key -> blobs.forget(key)?.let { blob(key, it) } }
            Msg.NEED_CHUNK -> needChunk(input)
            else -> return false
        }
        return true
    }

    private fun needGen(dimension: String, x: Int, z: Int) {
        val record = log.find(dimension, x, z)
        val known = record != null && !record.trimmed
        send(encoder.genFull(dimension, x, z, if (known) record!!.segments!!.filter { it.positions().isNotEmpty() } else null))
    }

    private val reported = HashMap<String, Int>()
    private val requested = HashMap<ColumnKey, Int>()
    private var otherBiomes = 0

    /** Once or twice may be bad luck with something else; a kind that cannot be repeated keeps coming back. */
    private fun literalKind(kind: String) {
        if (reported.merge(kind, 1, Int::plus)!! >= 3 && log.literalKinds.add(kind)) {
            PermaLan.LOG.info("Replica: {} comes out different on another computer, sending its blocks from now on", kind)
        }
    }

    /** The successor's column is not the same: compare section by section and send the blocks of the bad ones. */
    private fun needChunk(input: ByteIn) {
        val key = ColumnKey.parse(input.utf())
        val theirBiomes = input.long8()
        val theirs = HashMap<Int, Long>()
        repeat(input.varInt()) { theirs[input.zig()] = input.long8() }
        val theirLights = HashMap<Int, Long>()
        repeat(input.varInt()) { theirLights[input.zig()] = input.long8() }
        world.readColumn(key) { chunk -> answer(key, chunk, theirs, theirBiomes, theirLights) }
    }

    private fun answer(key: ColumnKey, chunk: CompoundTag, theirs: Map<Int, Long>, theirBiomes: Long, theirLights: Map<Int, Long>) {
        val mine = ChunkNbt.split(chunk)
        val sections = LinkedHashMap<SectionKey, SectionOps>()
        for ((y, hash) in mine.sections) {
            if (theirs[y] == hash) continue
            val section = SectionKey(key.folder, key.x, y, key.z)
            val blocks = world.section(chunk, y) ?: continue
            blocks.putAll(log.unstoredOps(section)) // the stored column may be older than what was already sent
            sections[section] = blocks
        }
        if (requested.merge(key, 1, Int::plus)!! >= 4) {
            PermaLan.LOG.info("Replica: chunk {} asked for again: {} sections differ, biomes {}", key, sections.keys.map { it.y }, mine.biomes != theirBiomes)
        }
        ops(sections)
        if (mine.biomes != theirBiomes) {
            if (++otherBiomes in FEW) PermaLan.LOG.info("Replica: the biomes of {} chunks came out different on the other computer", otherBiomes)
            send(ByteOut().u8(Msg.BIOMES).utf(key.toString()).raw(ReplicaLog.deflate(ChunkNbt.toBytes(ChunkNbt.biomes(chunk)))).toByteArray())
        }
        val lights = (theirLights.keys + mine.lights.keys).filterTo(HashSet()) { theirLights[it] != mine.lights[it] }
        if (lights.isNotEmpty()) {
            send(ByteOut().u8(Msg.LIGHTS).utf(key.toString()).raw(ChunkNbt.toBytes(ChunkNbt.lights(chunk, lights))).toByteArray())
        }
        // Also when nothing differs by now: the successor waits for an answer.
        send(ByteOut().u8(Msg.BLOB).raw(blobs.forget(key.toString()).let { blobs.encode(key.toString(), columnBlob(mine)) }!!).toByteArray())
        for ((name, value) in world.newer(key)) again(name, value)
    }

    companion object {
        /** When something is worth a line in the log again. */
        private val FEW = setOf(1, 10, 100, 1_000, 10_000)

        /** Value of a chunk's blob: the hash of its blocks and biomes, that of its light, then the rest of its data. */
        fun columnBlob(column: ChunkNbt.Column): ByteArray =
            ByteOut(4096).long8(column.hash).long8(column.light).raw(ChunkNbt.toBytes(column.rest)).toByteArray()

        /** Text that most chunks have, so that the first version of each one is small too. */
        val DICTIONARY: ByteArray = (
            "minecraft:chest\u0000minecraft:mob_spawner\u0000SpawnData\u0000entity\u0000LootTable\u0000LootTableSeed\u0000keepPacked\u0000components\u0000id\u0000x\u0000y\u0000z" +
                "block_ticks\u0000fluid_ticks\u0000minecraft:water\u0000minecraft:lava\u0000PostProcessing\u0000structures\u0000References\u0000starts\u0000" +
                "minecraft:mineshaft\u0000minecraft:trial_chambers\u0000minecraft:ancient_city\u0000block_entities\u0000blending_data\u0000" +
                "InhabitedTime\u0000LastUpdate\u0000Status\u0000minecraft:full\u0000DataVersion\u0000xPos\u0000yPos\u0000zPos"
            ).toByteArray(StandardCharsets.UTF_8)
    }
}
