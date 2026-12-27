// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag

class ChunkNbtTest {
    private fun state(name: String, vararg properties: Pair<String, String>) = CompoundTag().apply {
        putString("Name", name)
        if (properties.isNotEmpty()) put("Properties", CompoundTag().apply { properties.forEach { (k, v) -> putString(k, v) } })
    }

    private fun list(vararg tags: net.minecraft.nbt.Tag) = ListTag().apply { tags.forEach { add(it) } }

    /** Packs like Minecraft: at least 4 bits, entries never span two longs. */
    private fun pack(blocks: IntArray, paletteSize: Int): LongArray {
        val bits = maxOf(4, 32 - (paletteSize - 1).countLeadingZeroBits())
        val perLong = 64 / bits
        val out = LongArray((blocks.size + perLong - 1) / perLong)
        blocks.forEachIndexed { i, v -> out[i / perLong] = out[i / perLong] or (v.toLong() shl (i % perLong * bits)) }
        return out
    }

    private fun section(y: Int, palette: ListTag, blocks: IntArray?, light: Boolean = true) = CompoundTag().apply {
        putByte("Y", y.toByte())
        put("block_states", CompoundTag().apply {
            put("palette", palette)
            if (blocks != null) putLongArray("data", pack(blocks, palette.size))
        })
        put("biomes", CompoundTag().apply { put("palette", list(StringTag.valueOf("minecraft:plains"))) })
        if (light) putByteArray("SkyLight", ByteArray(2048))
    }

    private fun chunk(vararg sections: CompoundTag) = CompoundTag().apply {
        putString("Status", "minecraft:full")
        putLong("InhabitedTime", 7)
        putBoolean("isLightOn", true)
        put("Heightmaps", CompoundTag())
        put("block_entities", list(CompoundTag().apply { putString("id", "minecraft:chest") }))
        put("sections", list(*sections))
    }

    private fun hashOf(c: CompoundTag) = ChunkNbt.split(c).hash

    private val stone = state("minecraft:stone")
    private val lever = state("minecraft:lever", "powered" to "true", "face" to "wall")

    @Test
    fun `the hash does not depend on the order of the palette or of the properties`() {
        val lever2 = state("minecraft:lever", "face" to "wall", "powered" to "true")
        val a = section(0, list(stone, lever), IntArray(4096) { if (it == 77) 1 else 0 })
        val b = section(0, list(lever2, stone), IntArray(4096) { if (it == 77) 0 else 1 })
        assertEquals(hashOf(chunk(a)), hashOf(chunk(b)))
    }

    @Test
    fun `one block, its position or a biome change the hash`() {
        val base = hashOf(chunk(section(0, list(stone, lever), IntArray(4096) { if (it == 77) 1 else 0 })))
        assertNotEquals(base, hashOf(chunk(section(0, list(stone, lever), IntArray(4096) { if (it == 78) 1 else 0 }))))
        assertNotEquals(base, hashOf(chunk(section(0, list(stone), null))))
        val desert = section(0, list(stone, lever), IntArray(4096) { if (it == 77) 1 else 0 })
        (desert.get("biomes") as CompoundTag).put("palette", list(StringTag.valueOf("minecraft:desert")))
        assertNotEquals(base, hashOf(chunk(desert)))
    }

    @Test
    fun `an unused palette entry and a uniform section with data hash the same as the plain one`() {
        val plain = hashOf(chunk(section(0, list(stone), null)))
        assertEquals(plain, hashOf(chunk(section(0, list(stone, lever), IntArray(4096)))))
    }

    @Test
    fun `palettes over 16 entries use 5 bits and still match`() {
        val names = Array(20) { state("test:b$it") }
        val blocks = IntArray(4096) { it % 20 }
        val reversed = IntArray(4096) { 19 - it % 20 }
        assertEquals(
            hashOf(chunk(section(-4, list(*names), blocks))),
            hashOf(chunk(section(-4, list(*names.reversedArray()), reversed))),
        )
    }

    @Test
    fun `split and merge give the chunk back`() {
        val c = chunk(section(-4, list(stone), null), section(3, list(lever), null))
        val column = ChunkNbt.split(c)
        assertEquals(setOf(-4, 3), column.sections.keys)
        assertNull(column.rest.get("sections"))
        assertNull(column.rest.get("Heightmaps"))
        assertEquals(c, ChunkNbt.merge(c, column.rest))
        assertEquals(column.rest, ChunkNbt.fromBytes(ChunkNbt.toBytes(column.rest)))
    }

    @Test
    fun `merge takes the host's block entities and not the successor's`() {
        val own = chunk(section(0, list(stone), null)).apply { put("block_entities", ListTag()); putLong("InhabitedTime", 0) }
        val host = chunk(section(0, list(lever), null))
        val merged = ChunkNbt.merge(own, ChunkNbt.split(host).rest)
        assertEquals(host.get("block_entities"), merged.get("block_entities"))
        assertEquals(own.get("sections"), merged.get("sections"))
    }

    @Test
    fun `whether the light is finished is what the host says`() {
        val host = chunk(section(0, list(stone), null))
        val own = host.copy().apply { remove("isLightOn") }
        assertEquals(host, ChunkNbt.merge(own, ChunkNbt.split(host).rest))
        assertNull(ChunkNbt.merge(host, ChunkNbt.split(own).rest).get("isLightOn"))
    }

    @Test
    fun `a chunk of the base that nobody has changed is stored as it came`(@org.junit.jupiter.api.io.TempDir root: java.nio.file.Path) {
        val store = ShadowStore(root, version = 7)
        val base = chunk(section(0, list(stone), null)).apply { putInt("DataVersion", 7) }
        val own = store.load("region", 1, 2, base)!!.copy().apply {
            remove("isLightOn")
            put("sections", list(section(0, list(stone), null, light = false)))
        }
        assertEquals(base, store.store("region", 1, 2, own, 0))

        // From here on it has changes of the host: its own blocks and light, with the rest of the base.
        store.touched(ColumnKey("region", 1, 2))
        val changed = store.store("region", 1, 2, own, 0)!!
        assertEquals(own.get("sections"), changed.get("sections"))
        assertEquals(base.get("block_entities"), changed.get("block_entities"))
    }

    @Test
    fun `changes in a chunk of an earlier version are kept although the host has never stored it`(@org.junit.jupiter.api.io.TempDir root: java.nio.file.Path) {
        val key = ColumnKey("region", 1, 2)
        val store = ShadowStore(root, version = 7)
        // 26.4 converts a finished chunk to one whose biomes are still to be done.
        store.convert = { folder, tag ->
            tag.copy().apply {
                putInt("DataVersion", 7)
                putString("converted", folder)
                putString("Status", "minecraft:noise_biomes")
                put("retrogen", CompoundTag().apply { putString("target_status", "minecraft:full") })
            }
        }
        val base = chunk(section(0, list(stone), null)).apply { putInt("DataVersion", 6) }
        val loaded = store.load("region", 1, 2, base)!!.copy().apply { putInt("DataVersion", 7) }
        assertEquals(base, store.store("region", 1, 2, loaded, 0)) // nothing new in it
        assertEquals(base, store.store("region", 1, 2, loaded, 0))

        store.touched(key)
        val own = loaded.copy().apply { put("sections", list(section(0, list(lever), null))) }
        val changed = store.store("region", 1, 2, own, 0)!!
        assertEquals(own.get("sections"), changed.get("sections"))
        assertEquals(base.get("block_entities"), changed.get("block_entities"))
        assertEquals("region", changed.get("converted")?.let { (it as StringTag).toString().trim('"') })
        assertEquals(7, ChunkNbt.version(changed))
        assertTrue(ChunkNbt.isFull(changed)) // this world has done them
        assertNull(changed.get("retrogen"))
        assertEquals(changed, store.store("region", 1, 2, own, 0)) // and converted only once
    }

    @Test
    fun `a chest that is no longer there leaves nothing behind`() {
        fun at(x: Int, y: Int, z: Int) = CompoundTag().apply { putInt("x", x); putInt("y", y); putInt("z", z) }
        val air = state("minecraft:air")
        val data = IntArray(4096).also { it[(2 shl 8) or (3 shl 4) or 4] = 1 } // one lever at 4 2 3
        val c = chunk(section(0, list(air, lever), data), section(1, list(air), null))
        c.put("block_entities", list(at(-12, 2, 19), at(-11, 2, 19), at(4, 20, 3), at(4, 400, 3)))
        ChunkNbt.dropInAir(c)
        assertEquals(list(at(-12, 2, 19), at(4, 400, 3)), c.get("block_entities"))
    }

    @Test
    fun `biomes changed by the host are merged in`() {
        val host = chunk(section(0, list(stone), null), section(1, list(stone), null))
        val changed = host.copy()
        ((changed.get("sections") as ListTag)[1] as CompoundTag).put("biomes", CompoundTag().apply { put("palette", list(StringTag.valueOf("minecraft:desert"))) })
        assertEquals(ChunkNbt.split(host).sections, ChunkNbt.split(changed).sections)
        assertNotEquals(ChunkNbt.split(host).biomes, ChunkNbt.split(changed).biomes)
        assertEquals(hashOf(changed), hashOf(ChunkNbt.merge(host, ChunkNbt.split(changed).rest, ChunkNbt.biomes(changed))))
    }

    @Test
    fun `sections with only light have no hash, and unfinished chunks are not full`() {
        val lightOnly = CompoundTag().apply { putByte("Y", 20); putByteArray("SkyLight", ByteArray(2048)) }
        val c = chunk(section(0, list(stone), null), lightOnly)
        assertEquals(setOf(0), ChunkNbt.split(c).sections.keys)
        assertTrue(ChunkNbt.isFull(c))
        c.putString("Status", "minecraft:features")
        assertFalse(ChunkNbt.isFull(c))
        c.remove("Status")
        assertNull(ChunkNbt.status(c))
        c.putString("status", "minecraft:full") // 26.4
        assertTrue(ChunkNbt.isFull(c))
        assertEquals("minecraft:full", ChunkNbt.status(ChunkNbt.strip(c).first))
    }

    @Test
    fun `the block states of 26_3 are read, unknown forms and mixed versions are refused`() {
        val now = state("minecraft:lever", "powered" to "true").let { old ->
            CompoundTag().apply { put("id", old.get("Name")!!); put("properties", old.get("Properties")!!) }
        }
        val before = chunk(section(0, list(state("minecraft:lever", "powered" to "true")), null))
        assertEquals(hashOf(before), hashOf(chunk(section(0, list(now), null))))
        assertFailsWith<WireException> { hashOf(chunk(section(0, list(CompoundTag().apply { putString("block", "x") }), null))) }
        val later = before.copy().apply { putInt("DataVersion", 99_999) }
        assertFailsWith<WireException> { ChunkNbt.merge(before, ChunkNbt.split(later).rest) }
    }
}
