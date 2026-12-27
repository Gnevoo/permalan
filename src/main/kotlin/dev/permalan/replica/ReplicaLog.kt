// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.replica.gen.GenTrace
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** One decoration on the host. [segments] keeps the blocks only while they may still be asked for. */
class GenRecord(val dimension: String, val x: Int, val z: Int, val lights: String, segments: List<GenTrace.Segment>) {
    var segments: List<GenTrace.Segment>? = segments
        private set
    private val names = segments.map { it.name() }
    private val hashes = LongArray(segments.size) { segments[it].hash() }

    /** Forgets the blocks, except those of [literal] kinds, which every new successor needs. */
    fun trim(literal: Set<String>) {
        segments = segments?.map { if (it.name() in literal) it else GenTrace.Segment(it.name(), it.hash(), IntArray(0), emptyArray()) }
        trimmed = true
    }

    var trimmed = false
        private set

    fun message(literal: Set<String>): GenMessage = GenMessage(
        dimension, x, z, lights,
        names.indices.filter { names[it] !in literal }.fold(0L) { sum, i -> sum + share(names[i], hashes[i]) },
        segments.orEmpty().filter { it.name() in literal },
    )

    companion object {
        /** A segment without blocks has hash 0 and counts nothing: either side may have run it or not. */
        @JvmStatic
        fun share(name: String, hash: Long): Long = if (hash == 0L) 0 else ChunkNbt.mix(0, hash xor StateHash.ofName(name))
    }
}

/**
 * What has happened in the hosted world since its last copy in the cloud: with that copy and this log another
 * computer gets the same world. One thread only.
 *
 * An epoch starts at each save that is going to be uploaded ([mark]). When the upload is done ([committed]) the
 * epochs before it are no longer needed by anyone who starts from the new copy.
 */
class ReplicaLog(private val maxBlocks: Int = 4_000_000, private val keepGenBlocks: Int = 2048) {
    class Epoch(val id: Long, var head: String?) {
        val gen = ArrayList<GenRecord>()
        val ops = LinkedHashMap<SectionKey, SectionOps>()
        val blobs = LinkedHashMap<String, ByteArray?>()
    }

    private val epochs = ArrayDeque<Epoch>()
    private val recent = ArrayDeque<GenRecord>()
    private var blocks = 0L

    /** Kinds of features that cannot be repeated on another computer: their blocks always travel. */
    val literalKinds = HashSet<String>()

    /** Oldest copy that somebody is still downloading; its epochs are kept. */
    var pinned: String? = null

    /** False until an upload has finished since recording started, or after it grew too much. */
    val usable: Boolean get() = epochs.any { it.head != null }

    val head: String? get() = epochs.lastOrNull { it.head != null }?.head

    /** Recording starts with the world exactly as in [head], or with null when it has unsaved changes. */
    fun start(head: String?) {
        epochs.clear()
        recent.clear()
        blocks = 0
        epochs.add(Epoch(0, head))
    }

    fun gen(record: GenRecord) {
        epochs.last().gen.add(record)
        recent.add(record)
        while (recent.size > keepGenBlocks) recent.removeFirst().trim(literalKinds)
    }

    private var round = 0L
    private val unstored = HashMap<SectionKey, ArrayList<Pair<Long, SectionOps>>>()
    private val unstoredIn = HashMap<ColumnKey, HashSet<SectionKey>>()

    fun ops(changes: Map<SectionKey, SectionOps>) {
        for ((key, more) in changes) {
            unstored.getOrPut(key) { ArrayList(1) }.add(round to more)
            unstoredIn.getOrPut(ColumnKey(key.folder, key.x, key.z)) { HashSet() }.add(key)
        }
        val ops = epochs.last().ops
        for ((key, more) in changes) {
            val into = ops.getOrPut(key) { SectionOps() }
            blocks -= into.size
            into.putAll(more)
            blocks += into.size
        }
        if (blocks > maxBlocks) overflow()
    }

    /** Null = the file no longer exists. */
    fun blob(key: String, value: ByteArray?) {
        epochs.last().blobs[key] = value?.let(::deflate)
    }

    /** Something newer has it. */
    fun forget(key: String) = epochs.forEach { it.blobs.remove(key) }

    /** Like [blob], for something newer than what has just come: whoever gets both must get it last. */
    fun again(key: String, value: ByteArray) {
        forget(key)
        blob(key, value)
    }

    fun mark(id: Long) {
        epochs.add(Epoch(id, null))
    }

    fun committed(id: Long, head: String) {
        val epoch = epochs.firstOrNull { it.id == id } ?: return
        epoch.head = head
        prune()
    }

    fun prune() {
        val keep = epochs.indexOfFirst { pinned != null && it.head == pinned }.takeIf { it >= 0 }
            ?: epochs.indexOfLast { it.head != null }
        repeat(keep.coerceAtLeast(0)) { blocks -= epochs.removeFirst().ops.values.sumOf { it.size } }
    }

    /** Everything after the copy [head], oldest first, or null when it is not known from there. */
    fun since(head: String): List<Epoch>? {
        val from = epochs.indexOfLast { it.head == head }
        return if (from < 0) null else epochs.drop(from)
    }

    /**
     * Changes of a section that its stored column may not have yet. Older ones must not be put on top of it: some mods
     * write blocks without anybody being told, and what is stored is then the newer state.
     */
    fun unstoredOps(key: SectionKey): SectionOps {
        val out = SectionOps()
        unstored[key]?.forEach { out.putAll(it.second) }
        return out
    }

    /** The chunk of [key] has been stored as it was [at] some moment, in the order of [nextRound]. */
    fun stored(key: ColumnKey, at: Long = round) {
        val sections = unstoredIn.remove(key) ?: return
        val left = sections.filterTo(HashSet()) { section ->
            val batches = unstored[section] ?: return@filterTo false
            batches.removeIf { it.first < at }
            if (batches.isEmpty()) unstored.remove(section)
            batches.isNotEmpty()
        }
        if (left.isNotEmpty()) unstoredIn[key] = left
    }

    /** What is handed over from now on has happened until [at]. */
    fun nextRound(at: Long = round + 1) {
        round = at
    }

    fun find(dimension: String, x: Int, z: Int): GenRecord? {
        for (e in epochs.asReversed()) e.gen.lastOrNull { it.x == x && it.z == z && it.dimension == dimension }?.let { return it }
        return null
    }

    /** Nobody can start from here any more; the next upload makes it usable again. */
    private fun overflow() {
        val last = epochs.last()
        epochs.clear()
        recent.clear()
        blocks = 0
        epochs.add(Epoch(last.id, null))
    }

    companion object {
        fun deflate(b: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(b.size / 4 + 32)
            val deflater = Deflater(6)
            DeflaterOutputStream(out, deflater).use { it.write(b) }
            deflater.end()
            return out.toByteArray()
        }

        fun inflate(b: ByteArray): ByteArray = InflaterInputStream(b.inputStream()).use { it.readBytes() }
    }
}
