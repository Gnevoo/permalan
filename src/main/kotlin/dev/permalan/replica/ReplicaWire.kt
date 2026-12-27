// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.replica.gen.GenTrace
import java.util.TreeMap
import net.minecraft.world.level.block.state.BlockState

/** A name travels once; after that, its number. Both ends see the same messages in the same order. */
class NameWriter<T : Any>(private val text: (T) -> String) {
    private val ids = HashMap<T, Int>()

    fun write(out: ByteOut, value: T) {
        val id = ids[value]
        if (id != null) {
            out.varInt(id + 1)
            return
        }
        out.varInt(0).utf(text(value))
        ids[value] = ids.size
    }
}

class NameReader<T : Any>(private val parse: (String) -> T) {
    private val values = ArrayList<T>()

    fun read(input: ByteIn): T {
        val id = input.varInt()
        if (id == 0) return parse(input.utf()).also { values.add(it) }
        return values.getOrNull(id - 1) ?: throw WireException("Unknown name $id of ${values.size}")
    }
}

/** A 16-block cube. [folder] is the dimension's folder inside the world, "" for the overworld in old versions. */
data class SectionKey(val folder: String, val x: Int, val y: Int, val z: Int)

data class ColumnKey(val folder: String, val x: Int, val z: Int) {
    override fun toString() = "$folder|$x|$z"

    companion object {
        fun parse(text: String): ColumnKey {
            val parts = text.split('|')
            if (parts.size != 3) throw WireException("Not a column: $text")
            return ColumnKey(parts[0], parts[1].toIntOrNull() ?: throw WireException(text), parts[2].toIntOrNull() ?: throw WireException(text))
        }
    }
}

/** Position inside the section (y, z, x: 4 bits each) -> final state. */
typealias SectionOps = TreeMap<Int, BlockState>

/** One decorated chunk as the successor gets it. [hash] covers the segments that are not in [literals]. */
class GenMessage(
    val dimension: String,
    val x: Int,
    val z: Int,
    val lights: String,
    val hash: Long,
    val literals: List<GenTrace.Segment>,
)

/** Message types, both directions. The first byte of every message. */
object Msg {
    // host to successor
    const val BEGIN = 1
    const val GEN = 2
    const val MARK = 3
    const val OPS = 4
    const val BLOB = 5
    const val BIOMES = 6
    const val GEN_FULL = 7
    const val DELETED = 8
    const val PREPARE = 9
    const val FINAL = 10
    const val SWITCH = 11
    const val CANCEL = 12

    /** Another message, compressed. Either direction. */
    const val ZIP = 13
    const val LIGHTS = 14
    const val REHEARSE = 15

    /** What came before belongs together and is all there was at that moment: the world can go on from here. */
    const val POINT = 16

    /** The cloud has a new copy of the world, and everything in it has been sent before: its head. */
    const val HEAD = 17

    // successor to host
    const val BASE_READY = 32
    const val NEED_GEN = 33
    const val NEED_BLOB = 34
    const val NEED_CHUNK = 35
    const val PROGRESS = 36
    const val READY = 37
    const val VERIFIED = 38
    const val FAILED = 39
    const val KIND = 40
}

/** Blobs are compressed already, with a better dictionary. */
fun zipMessage(message: ByteArray): ByteArray {
    if (message.size < 200 || message[0].toInt() == Msg.BLOB) return message
    val small = ReplicaLog.deflate(message)
    return if (small.size + 1 < message.size) byteArrayOf(Msg.ZIP.toByte()) + small else message
}

fun unzipMessage(message: ByteArray): ByteArray =
    if (message.isNotEmpty() && message[0].toInt() == Msg.ZIP) ReplicaLog.inflate(message.copyOfRange(1, message.size)) else message

/** Encodes what the host sends. One per successor: it holds the names already sent. */
class HostEncoder {
    private val names = NameWriter<String> { it }
    private val states = NameWriter<BlockState>(StateHash::name)

    fun gen(m: GenMessage): ByteArray = ByteOut().u8(Msg.GEN).also { out ->
        names.write(out, m.dimension)
        out.zig(m.x).zig(m.z).utf(m.lights).long8(m.hash).varInt(m.literals.size)
        m.literals.forEach { segment(out, it) }
    }.toByteArray()

    fun genFull(dimension: String, x: Int, z: Int, segments: List<GenTrace.Segment>?): ByteArray =
        ByteOut().u8(Msg.GEN_FULL).also { out ->
            names.write(out, dimension)
            out.zig(x).zig(z).varInt(if (segments == null) 0 else segments.size + 1)
            segments?.forEach { segment(out, it) }
        }.toByteArray()

    private fun segment(out: ByteOut, s: GenTrace.Segment) {
        names.write(out, s.name())
        out.long8(s.hash()).varInt(s.positions().size)
        val order = s.positions().indices.sortedBy { s.positions()[it] }
        var previous = 0
        for (i in order) {
            out.varInt(s.positions()[i] - previous)
            states.write(out, s.states()[i])
            previous = s.positions()[i]
        }
    }

    fun ops(sections: Map<SectionKey, SectionOps>): ByteArray = ByteOut(4096).u8(Msg.OPS).varInt(sections.size).also { out ->
        var last = SectionKey("", 0, 0, 0)
        for ((key, ops) in sections) {
            names.write(out, key.folder)
            out.zig(key.x - last.x).zig(key.y - last.y).zig(key.z - last.z).varInt(ops.size)
            last = key
            var previous = 0
            for ((pos, state) in ops) {
                out.varInt(pos - previous)
                states.write(out, state)
                previous = pos
            }
        }
    }.toByteArray()
}

/** The other end of [HostEncoder]. Not thread-safe, like it. */
class HostDecoder(parseState: (String) -> BlockState) {
    private val names = NameReader { it }
    private val states = NameReader(parseState)

    fun gen(input: ByteIn): GenMessage = GenMessage(
        names.read(input), input.zig(), input.zig(), input.utf(), input.long8(), List(count(input)) { segment(input) },
    )

    class Full(val dimension: String, val x: Int, val z: Int, val segments: List<GenTrace.Segment>?)

    fun genFull(input: ByteIn): Full {
        val dimension = names.read(input)
        val x = input.zig()
        val z = input.zig()
        val n = count(input)
        return Full(dimension, x, z, if (n == 0) null else List(n - 1) { segment(input) })
    }

    private fun segment(input: ByteIn): GenTrace.Segment {
        val name = names.read(input)
        val hash = input.long8()
        val n = count(input)
        val positions = IntArray(n)
        var previous = 0
        val blocks = Array(n) { i ->
            previous += input.varInt()
            positions[i] = previous
            states.read(input)
        }
        return GenTrace.Segment(name, hash, positions, blocks)
    }

    fun ops(input: ByteIn): Map<SectionKey, SectionOps> {
        val out = LinkedHashMap<SectionKey, SectionOps>()
        var last = SectionKey("", 0, 0, 0)
        repeat(count(input)) {
            val folder = names.read(input)
            val key = SectionKey(folder, last.x + input.zig(), last.y + input.zig(), last.z + input.zig())
            last = key
            val ops = SectionOps()
            var previous = 0
            repeat(count(input)) {
                previous += input.varInt()
                if (previous !in 0..4095) throw WireException("Block $previous outside its section")
                ops[previous] = states.read(input)
            }
            out[key] = ops
        }
        return out
    }

    /** Every element takes at least one byte, so a larger number is garbage. */
    private fun count(input: ByteIn): Int = input.varInt().also {
        if (it < 0 || it > input.remaining + 1) throw WireException("Impossible count $it")
    }
}
