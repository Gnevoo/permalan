// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import net.minecraft.nbt.ByteArrayTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.LongArrayTag
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.NumericTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag

/**
 * A chunk as Minecraft stores it, split in two: what the successor produces by itself (blocks, biomes, light,
 * heightmaps) and [Column.rest], everything else (block entities, scheduled ticks, data of mods). Of the blocks
 * only a hash travels. Works on names, so it does not depend on the numeric ids of a launch.
 */
object ChunkNbt {
    private const val SECTIONS = "sections"
    private const val BLOCK_ENTITIES = "block_entities"
    private val OWN = setOf(SECTIONS, "Heightmaps")
    private val LIGHTS = listOf("BlockLight", "SkyLight")
    private val STATUS = setOf("Status", "status") // the second one since 26.4
    private val VISIBLE = STATUS + setOf("DataVersion", "xPos", "yPos", "zPos", "structures", "blending_data", "LastUpdate", "InhabitedTime", "isLightOn",
        "starlight.light_version") // without it Starlight computes all the light again

    /** What Minecraft still has to do with a chunk it has converted. */
    private val PENDING = setOf("retrogen", "below_zero_retrogen", "UpgradeData")

    /**
     * [sections]: section height -> hash of its blocks. [biomes]: hash of all the biomes of the chunk.
     * [lights]: section height -> hash of its light, for those that have any.
     */
    class Column(val rest: CompoundTag, val sections: Map<Int, Long>, val biomes: Long, val lights: Map<Int, Long>) {
        val hash: Long = hash(sections, biomes)
        val light: Long = lights.entries.fold(0L) { sum, (y, h) -> sum + mix(y, h) }

        /** Only what it takes to compare. */
        fun bare() = Column(CompoundTag(), sections, biomes, lights)
    }

    fun hash(sections: Map<Int, Long>, biomes: Long): Long =
        sections.entries.fold(StateHash.ofName("biomes") xor biomes) { sum, (y, h) -> sum + mix(y, h) }

    fun isFull(chunk: CompoundTag): Boolean = status(chunk).let { it == "minecraft:full" || it == "full" }

    /** How far its generation has come; null in a form this mod does not know, or from before 1.18. */
    fun status(chunk: CompoundTag): String? = STATUS.firstNotNullOfOrNull { chunk.get(it) }?.let(::string)

    /** The version of Minecraft that wrote it. Parts of different versions must never be put together. */
    fun version(chunk: CompoundTag): Int = (chunk.get("DataVersion") as? NumericTag)?.let(::int) ?: 0

    fun split(chunk: CompoundTag): Column {
        val rest = CompoundTag()
        for (key in keys(chunk)) if (key !in OWN) rest.put(key, chunk.get(key)!!)
        val blocks = HashMap<Int, Long>()
        val lights = HashMap<Int, Long>()
        var biomes = 0L
        for (section in sections(chunk)) {
            val y = height(section)
            lightHash(section)?.let { lights[y] = it }
            blocks[y] = blocksHash(section) ?: continue // only light in it
            biomes += mix(y, biomesHash(section))
        }
        return Column(rest, blocks, biomes, lights)
    }

    /** What world generation and light need of a finished chunk, and everything it had (for [merge]). */
    fun strip(chunk: CompoundTag): Pair<CompoundTag, CompoundTag> {
        val visible = CompoundTag()
        val rest = CompoundTag()
        for (key in keys(chunk)) {
            if (key in OWN || key in VISIBLE) visible.put(key, chunk.get(key)!!)
            if (key !in OWN) rest.put(key, chunk.get(key)!!)
        }
        return visible to rest
    }

    /**
     * What a chunk of an earlier version had, from [converted], for [merge] with [own], the same chunk after Minecraft
     * has done all that the conversion had left for later. How far it has come is therefore what [own] says.
     */
    fun restOfConverted(converted: CompoundTag, own: CompoundTag): CompoundTag {
        val rest = CompoundTag()
        for (key in keys(converted)) if (key !in OWN && key !in VISIBLE && key !in PENDING) rest.put(key, converted.get(key)!!)
        for (key in keys(own)) if (key in VISIBLE) rest.put(key, own.get(key)!!)
        return rest
    }

    /** Takes out of [chunk] the block entities whose block is gone: Minecraft complains about each of them. */
    fun dropInAir(chunk: CompoundTag) {
        val all = chunk.get(BLOCK_ENTITIES) as? ListTag ?: return
        val sections = HashMap<Int, Pair<List<String>, IntArray>?>()
        all.removeIf { tag ->
            val (x, y, z) = (tag as? CompoundTag)?.let(::position)?.split(',')?.map(String::toInt) ?: return@removeIf false
            val (names, indexes) = sections.getOrPut(y shr 4) { blocks(chunk, y shr 4) } ?: return@removeIf false
            val index = (y and 15 shl 8) or (z and 15 shl 4) or (x and 15)
            names.getOrNull(if (names.size == 1) 0 else indexes[index]) == "minecraft:air"
        }
    }

    /** Text of the states in a section and which one each of its 4096 blocks has; null when it has no blocks. */
    fun blocks(chunk: CompoundTag, y: Int): Pair<List<String>, IntArray>? {
        val blocks = sections(chunk).firstOrNull { height(it) == y }?.get("block_states") as? CompoundTag ?: return null
        val names = (blocks.get("palette") as? ListTag ?: return null).map(::stateName)
        return names to IntArray(4096).also { out -> unpack(names.size, longs(blocks), 4096, 4) { i, index -> out[i] = index } }
    }

    /** The biomes of [chunk], one entry per section height, for [merge]. */
    fun biomes(chunk: CompoundTag): CompoundTag {
        val out = CompoundTag()
        for (section in sections(chunk)) section.get("biomes")?.let { out.put(height(section).toString(), it) }
        return out
    }

    /** The light of the sections at [heights], one entry each, empty where [chunk] has none. For [merge]. */
    fun lights(chunk: CompoundTag, heights: Set<Int>): CompoundTag {
        val out = CompoundTag()
        for (y in heights) out.put(y.toString(), CompoundTag())
        for (section in sections(chunk)) {
            val to = out.get(height(section).toString()) as? CompoundTag ?: continue
            for (kind in LIGHTS) section.get(kind)?.let { to.put(kind, it) }
        }
        return out
    }

    /** [old] with the sections that [more] has replaced. */
    fun mergeLights(old: CompoundTag?, more: CompoundTag): CompoundTag {
        val out = CompoundTag()
        if (old != null) for (key in keys(old)) out.put(key, old.get(key)!!)
        for (key in keys(more)) out.put(key, more.get(key)!!)
        return out
    }

    private fun setLights(chunk: CompoundTag, lights: CompoundTag) {
        val sections = chunk.get(SECTIONS) as? ListTag ?: return
        val present = sections(chunk).associateBy(::height)
        for (key in keys(lights)) {
            val light = lights.get(key) as CompoundTag
            val section = present[key.toInt()] ?: CompoundTag().also {
                if (keys(light).isEmpty()) return@also
                it.putByte("Y", key.toInt().toByte())
                sections.add(it)
            }
            for (kind in LIGHTS) light.get(kind).let { if (it == null) section.remove(kind) else section.put(kind, it) }
        }
        sections.removeIf { it is CompoundTag && keys(it).size == 1 } // only its height is left
    }

    /**
     * [own] with everything that is not blocks, biomes, light or heightmaps taken from [rest], with [biomes] when
     * somebody changed them (a command or a mod) and with [lights] where light came out different.
     */
    fun merge(own: CompoundTag, rest: CompoundTag, biomes: CompoundTag? = null, lights: CompoundTag? = null): CompoundTag {
        if (version(own) != version(rest)) throw WireException("Chunk data of versions ${version(own)} and ${version(rest)}")
        val out = CompoundTag()
        for (key in keys(rest)) out.put(key, rest.get(key)!!)
        for (key in OWN) own.get(key)?.let { out.put(key, it) }
        if (biomes != null) for (section in sections(out)) biomes.get(height(section).toString())?.let { section.put("biomes", it) }
        if (lights != null) setLights(out, lights)
        return out
    }

    /** Where a block entity is, or null if that is not what [tag] is. */
    fun position(tag: CompoundTag): String? {
        val at = listOf("x", "y", "z").map { (tag.get(it) as? NumericTag)?.let(::int) ?: return null }
        return at.joinToString(",")
    }

    /** Puts newer block entities in the data of a chunk. */
    fun putBlockEntities(rest: CompoundTag, newer: Map<String, CompoundTag>) {
        val all = ListTag()
        (rest.get(BLOCK_ENTITIES) as? ListTag)?.filterIsInstance<CompoundTag>()?.forEach { if (position(it) !in newer) all.add(it) }
        all.addAll(newer.values)
        rest.put(BLOCK_ENTITIES, all)
    }

    fun toBytes(tag: CompoundTag): ByteArray {
        val out = ByteArrayOutputStream(4096)
        DataOutputStream(out).use { NbtIo.write(tag, it) }
        return out.toByteArray()
    }

    fun fromBytes(data: ByteArray): CompoundTag = DataInputStream(ByteArrayInputStream(data)).use {
        //? if >=1.20.2 {
        NbtIo.read(it, NbtAccounter.unlimitedHeap())
        //?} else {
        /*NbtIo.read(it, NbtAccounter.UNLIMITED)
        *///?}
    }

    private fun sections(chunk: CompoundTag): List<CompoundTag> =
        (chunk.get(SECTIONS) as? ListTag)?.filterIsInstance<CompoundTag>().orEmpty()

    private fun height(section: CompoundTag): Int = (section.get("Y") as? NumericTag)?.let(::int) ?: Int.MIN_VALUE

    private fun blocksHash(section: CompoundTag): Long? {
        val blocks = section.get("block_states") as? CompoundTag ?: return null
        val states = (blocks.get("palette") as? ListTag ?: return null).map { StateHash.ofName(stateName(it)) }
        return container(states, longs(blocks), 4096, 4)
    }

    private fun lightHash(section: CompoundTag): Long? {
        var hash: Long? = null
        for ((i, kind) in LIGHTS.withIndex()) {
            val data = (section.get(kind) as? ByteArrayTag)?.asByteArray ?: continue
            var h = i + 1L
            for (b in data) h = (h xor b.toLong()) * 0x100000001b3L
            hash = (hash ?: 0L) + mix(i, h)
        }
        return hash
    }

    private fun biomesHash(section: CompoundTag): Long {
        val biomes = section.get("biomes") as? CompoundTag ?: return 0
        val names = (biomes.get("palette") as? ListTag)?.map { StateHash.ofName(string(it)) }.orEmpty()
        return container(names, longs(biomes), 64, 1)
    }

    private fun container(palette: List<Long>, data: LongArray?, size: Int, minBits: Int): Long {
        if (palette.isEmpty()) return 0
        var sum = 0L
        unpack(palette.size, data, size, minBits) { i, index -> sum += mix(i, palette.getOrElse(index) { 0L }) }
        return sum
    }

    private inline fun unpack(palette: Int, data: LongArray?, size: Int, minBits: Int, use: (Int, Int) -> Unit) {
        val bits = maxOf(minBits, 32 - (palette - 1).countLeadingZeroBits())
        val perLong = 64 / bits
        val mask = (1L shl bits) - 1
        val single = palette == 1 || data == null || data.size < (size + perLong - 1) / perLong
        for (i in 0 until size) use(i, if (single) 0 else (data!![i / perLong] ushr (i % perLong * bits) and mask).toInt())
    }

    /** One block's share of a hash. The shares are added, so they can come in any order. */
    @JvmStatic
    fun mix(position: Int, state: Long): Long {
        var m = (position * -0x61c8864680b583ebL) xor state
        m = (m xor (m ushr 29)) * -0x40a7b892e31b1a47L
        return m xor (m ushr 32)
    }

    /** Same text as BlockStateParser.serialize: the properties are in alphabetical order. */
    private fun stateName(tag: Tag): String {
        if (tag !is CompoundTag) return string(tag)
        // Since 26.3 with other names, and a block in its ordinary state is only its id.
        val name = string(tag.get("Name") ?: tag.get("id"))
        // Never guess: two unreadable states would look the same.
        if (name.isEmpty()) throw WireException("Unknown form of a block state: ${keys(tag)}")
        val properties = (tag.get("Properties") ?: tag.get("properties")) as? CompoundTag ?: return name
        return keys(properties).sorted().joinToString(",", "$name[", "]") { it + "=" + string(properties.get(it)) }
    }

    private fun longs(container: CompoundTag?): LongArray? = (container?.get("data") as? LongArrayTag)?.asLongArray

    fun keys(tag: CompoundTag): Set<String> =
        //? if >=1.21.5 {
        /*tag.keySet()
        *///?} else {
        tag.allKeys
        //?}

    private fun string(tag: Tag?): String =
        //? if >=1.21.5 {
        /*(tag as? StringTag)?.value() ?: ""
        *///?} else {
        (tag as? StringTag)?.asString ?: ""
        //?}

    private fun int(tag: NumericTag): Int =
        //? if >=1.21.5 {
        /*tag.intValue()
        *///?} else {
        tag.asInt
        //?}
}
