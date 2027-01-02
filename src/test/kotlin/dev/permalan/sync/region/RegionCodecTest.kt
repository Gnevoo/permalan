// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegionCodecTest {

    private fun intToBytes(value: Int) = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun putInt(target: ByteArray, offset: Int, value: Int) {
        val b = intToBytes(value)
        for (i in 0 until 4) target[offset + i] = b[i]
    }

    @Test
    fun `round trip mixed chunks and external entries`() {
        val rng = Random(1234L)
        val indexes = (0 until 1024).shuffled(rng).take(50)
        val compressionTypes = intArrayOf(1, 2, 3, 4)
        val entries = ArrayList<ChunkEntry>()
        for ((i, index) in indexes.withIndex()) {
            val timestamp = rng.nextInt()
            val compressionType = compressionTypes[rng.nextInt(compressionTypes.size)]
            val external = i == 0 || i == 1
            val payload = if (external) {
                ByteArray(0)
            } else {
                val size = rng.nextInt(0, 20_001)
                rng.nextBytes(size)
            }
            entries.add(ChunkEntry(index, timestamp, compressionType, external, payload))
        }
        val expected = entries.sortedBy { it.index }

        val bytes = RegionCodec.write(entries)
        assertEquals(0, bytes.size % 4096)
        val data = RegionCodec.read(bytes)

        assertEquals(emptyList(), data.warnings)
        assertEquals(expected, data.entries)
        assertEquals(expected.map { it.contentHash() }, data.entries.map { it.contentHash() })
    }

    @Test
    fun `hand built file with out of order sectors gap and trailing garbage`() {
        // Header (sectors 0-1); index 12 at sectors 3-4; gap at sector 5; index 2 at sector 6;
        // gap at sector 7; index 7 at sectors 8-9; then 100 bytes of trailing garbage.
        val file = ByteArray(10 * 4096 + 100)
        val payloadA = ByteArray(4096) { (it % 251).toByte() } // index 12, 2 sectors
        val payloadB = byteArrayOf(10, 20, 30, 40) // index 2, 1 sector
        val payloadC = ByteArray(5000) { (it * 7).toByte() } // index 7, 2 sectors

        putInt(file, 12 * 4, (3 shl 8) or 2)
        putInt(file, 4096 + 12 * 4, 1111)
        putInt(file, 3 * 4096, 1 + payloadA.size)
        file[3 * 4096 + 4] = 2
        System.arraycopy(payloadA, 0, file, 3 * 4096 + 5, payloadA.size)

        putInt(file, 2 * 4, (6 shl 8) or 1)
        putInt(file, 4096 + 2 * 4, 2222)
        putInt(file, 6 * 4096, 1 + payloadB.size)
        file[6 * 4096 + 4] = 1
        System.arraycopy(payloadB, 0, file, 6 * 4096 + 5, payloadB.size)

        putInt(file, 7 * 4, (8 shl 8) or 2)
        putInt(file, 4096 + 7 * 4, 3333)
        putInt(file, 8 * 4096, 1 + payloadC.size)
        file[8 * 4096 + 4] = 3
        System.arraycopy(payloadC, 0, file, 8 * 4096 + 5, payloadC.size)

        for (i in 10 * 4096 until file.size) file[i] = 0x5A

        val data = RegionCodec.read(file)
        assertEquals(emptyList(), data.warnings)
        assertEquals(listOf(2, 7, 12), data.entries.map { it.index })
        assertEquals(ChunkEntry(2, 2222, 1, false, payloadB), data.entries[0])
        assertEquals(ChunkEntry(7, 3333, 3, false, payloadC), data.entries[1])
        assertEquals(ChunkEntry(12, 1111, 2, false, payloadA), data.entries[2])
    }

    @Test
    fun `corrupt entry beyond file end is skipped with one warning`() {
        val good1 = ChunkEntry(3, 100, 2, false, ByteArray(100) { it.toByte() })
        val bad = ChunkEntry(5, 200, 1, false, ByteArray(50) { (it + 1).toByte() })
        val good2 = ChunkEntry(9, 300, 3, false, ByteArray(10_000) { it.toByte() })
        val bytes = RegionCodec.write(listOf(good1, bad, good2))

        // Point index 5 at sector offset 5000 (far beyond the file).
        putInt(bytes, 5 * 4, (5000 shl 8) or 1)
        val data = RegionCodec.read(bytes)

        assertEquals(listOf(good1, good2), data.entries)
        assertEquals(1, data.warnings.size)
    }

    @Test
    fun `empty file and 100 byte file`() {
        val empty = RegionCodec.read(ByteArray(0))
        assertEquals(emptyList(), empty.entries)
        assertEquals(emptyList(), empty.warnings)

        val short = RegionCodec.read(ByteArray(100))
        assertEquals(emptyList(), short.entries)
        assertEquals(1, short.warnings.size)
    }

    @Test
    fun `contentHash depends on payload and compression type`() {
        val base = ChunkEntry(4, 42, 2, false, byteArrayOf(1, 2, 3, 4))
        assertEquals(base.contentHash(), base.copy().contentHash())

        val changedPayload = base.copy(payload = byteArrayOf(1, 2, 3, 5))
        assertNotEquals(base.contentHash(), changedPayload.contentHash())

        val changedCompression = base.copy(compressionType = 3)
        assertNotEquals(base.contentHash(), changedCompression.contentHash())
    }

    @Test
    fun `parse file name and chunk coords`() {
        assertEquals(-3 to 7, RegionCodec.parseRegionFileName("r.-3.7.mca"))
        assertNull(RegionCodec.parseRegionFileName("r.0.0.mcc"))
        assertNull(RegionCodec.parseRegionFileName("something.mca"))

        assertEquals(-32 + 1 to 64 + 1, RegionCodec.chunkCoords(-1, 2, 33))
    }

    @Test
    fun `write rejects duplicate indexes`() {
        val a = ChunkEntry(10, 1, 2, false, byteArrayOf(1))
        val b = ChunkEntry(10, 2, 2, false, byteArrayOf(2, 3))
        assertFailsWith<IllegalArgumentException> {
            RegionCodec.write(listOf(a, b))
        }
    }

    //? if >=1.15 || <1.12 || !forge {
    @Test
    fun `write rejects chunk needing more than 255 sectors`() {
        // 255 sectors hold 4 + 5 + payload bytes max: payload <= 255*4096 - 5 = 1_044_475.
        val tooBig = ChunkEntry(1, 1, 3, false, ByteArray(255 * 4096 - 4))
        val error = assertFailsWith<IllegalArgumentException> { RegionCodec.write(listOf(tooBig)) }
        assertTrue(error.message!!.contains("255"))

        val maxOk = ChunkEntry(1, 1, 3, false, ByteArray(255 * 4096 - 5))
        val data = RegionCodec.read(RegionCodec.write(listOf(maxOk)))
        assertEquals(listOf(maxOk), data.entries)
        assertEquals(emptyList(), data.warnings)
    }
    //?} else {
    /*@Test
    fun `chunks of more than 255 sectors stay in the region file`() {
        val long = ChunkEntry(1, 1, 2, false, ByteArray(300 * 4096) { it.toByte() })
        val next = ChunkEntry(2, 1, 2, false, byteArrayOf(1, 2, 3))
        val data = RegionCodec.read(RegionCodec.write(listOf(long, next)))
        assertEquals(listOf(long, next), data.entries)
        assertEquals(emptyList(), data.warnings)
    }
    *///?}

    @Test
    fun `write path and read path round trip with overwrite`(@TempDir dir: Path) {
        val path = dir.resolve("r.0.0.mca")
        val first = listOf(ChunkEntry(2, 10, 1, false, byteArrayOf(1, 2, 3)))
        RegionCodec.write(path, first)
        assertEquals(RegionData(first, emptyList()), RegionCodec.read(path))

        val second = listOf(
            ChunkEntry(1, 20, 2, false, ByteArray(9000) { it.toByte() }),
            ChunkEntry(30, 40, 4, true, ByteArray(0)),
        )
        RegionCodec.write(path, second)
        assertEquals(RegionData(second.sortedBy { it.index }, emptyList()), RegionCodec.read(path))
        assertEquals(0, Files.size(path) % 4096)
        assertEquals(1, Files.list(dir).use { it.count() }.toInt())
    }
}
