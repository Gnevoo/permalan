// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import java.nio.file.Paths
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.DeflaterOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChunkPosCheckTest {

    @TempDir
    lateinit var tmp: Path

    private fun nbt(build: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeByte(10) // root: TAG_Compound
        data.writeUTF("") // root name
        data.build()
        data.writeByte(0) // TAG_End of root compound
        data.flush()
        return out.toByteArray()
    }

    private fun DataOutputStream.namedInt(name: String, value: Int) {
        writeByte(3)
        writeUTF(name)
        writeInt(value)
    }

    private fun DataOutputStream.namedIntArray(name: String, values: IntArray) {
        writeByte(11)
        writeUTF(name)
        writeInt(values.size)
        for (v in values) writeInt(v)
    }

    /** Region chunk NBT with xPos/zPos plus a nested compound and a list of ints to exercise skipping. */
    private fun chunkNbt(x: Int, z: Int): ByteArray = nbt {
        namedInt("xPos", x)
        namedInt("zPos", z)
        writeByte(10) // nested compound
        writeUTF("nested")
        writeByte(4) // long
        writeUTF("seed")
        writeLong(123456789L)
        writeByte(0) // end nested compound
        writeByte(9) // list
        writeUTF("heights")
        writeByte(3) // element type: int
        writeInt(2)
        writeInt(7)
        writeInt(8)
        writeByte(12) // long array
        writeUTF("packed")
        writeInt(1)
        writeLong(42L)
    }

    private fun zlib(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun entry(index: Int, payload: ByteArray, compressionType: Int = 2): ChunkEntry =
        ChunkEntry(index, 0, compressionType, false, payload)

    /** A chunk as Minecraft wrote it before 1.18: everything inside "Level", next to the data version. */
    private fun oldChunkNbt(x: Int, z: Int): ByteArray = nbt {
        writeByte(10)
        writeUTF("Level")
        writeByte(10) // a compound with a decoy position
        writeUTF("Structures")
        namedInt("xPos", 999)
        writeByte(0)
        namedInt("xPos", x)
        namedInt("zPos", z)
        writeByte(0) // end of Level
        namedInt("DataVersion", 2586)
    }

    @Test
    fun `chunks from before 1_18 are checked too`() {
        val (x, z) = RegionCodec.chunkCoords(-1, 0, 33)
        val right = RegionCodec.write(listOf(entry(33, zlib(oldChunkNbt(x, z)))))
        assertEquals(emptyList(), ChunkPosCheck.problems(right, -1, 0, "region"))

        val wrong = RegionCodec.write(listOf(entry(33, zlib(oldChunkNbt(x + 1, z)))))
        assertEquals(listOf("slot 33: holds chunk ${x + 1},$z, expected $x,$z"), ChunkPosCheck.problems(wrong, -1, 0, "region"))
    }

    @Test
    fun `correct region r -1 0 with slots 0 and 33 has no problems`() {
        val (x0, z0) = RegionCodec.chunkCoords(-1, 0, 0)
        val (x33, z33) = RegionCodec.chunkCoords(-1, 0, 33)
        assertEquals(-32 to 0, x0 to z0)
        assertEquals(-31 to 1, x33 to z33)

        val bytes = RegionCodec.write(listOf(
            entry(0, zlib(chunkNbt(x0, z0))),
            entry(33, zlib(chunkNbt(x33, z33))),
        ))
        assertEquals(emptyList(), ChunkPosCheck.problems(bytes, -1, 0, "region"))

        val file = tmp.resolve("r.-1.0.mca")
        Files.write(file, bytes)
        assertEquals(emptyList(), ChunkPosCheck.problems(file, "region"))
    }

    @Test
    fun `swapped payloads report both slots`() {
        val (x0, z0) = RegionCodec.chunkCoords(-1, 0, 0)
        val (x33, z33) = RegionCodec.chunkCoords(-1, 0, 33)
        val bytes = RegionCodec.write(listOf(
            entry(0, zlib(chunkNbt(x33, z33))),
            entry(33, zlib(chunkNbt(x0, z0))),
        ))

        val problems = ChunkPosCheck.problems(bytes, -1, 0, "region")

        assertEquals(2, problems.size)
        assertEquals("slot 0: holds chunk $x33,$z33, expected $x0,$z0", problems[0])
        assertEquals("slot 33: holds chunk $x0,$z0, expected $x33,$z33", problems[1])
    }

    @Test
    fun `garbage payload is reported as corrupt`() {
        val bytes = RegionCodec.write(listOf(entry(0, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))))
        val problems = ChunkPosCheck.problems(bytes, 0, 0, "region")
        assertEquals(1, problems.size)
        assertTrue(problems[0].startsWith("slot 0: corrupt ("), problems[0])
    }

    @Test
    fun `uncompressed and gzip payloads are checked too`() {
        val gzipOut = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gzipOut).use { it.write(chunkNbt(2, 0)) }
        val gzipChunk2 = gzipOut.toByteArray()
        val bytes = RegionCodec.write(listOf(
            entry(1, chunkNbt(1, 0), compressionType = 3),
            entry(2, gzipChunk2, compressionType = 1),
        ))
        assertEquals(emptyList(), ChunkPosCheck.problems(bytes, 0, 0, "region"))

        val gzipWrong = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gzipWrong).use { it.write(chunkNbt(1, 0)) }
        val wrong = RegionCodec.write(listOf(entry(2, gzipWrong.toByteArray(), compressionType = 1)))
        assertEquals(
            listOf("slot 2: holds chunk 1,0, expected 2,0"),
            ChunkPosCheck.problems(wrong, 0, 0, "region"),
        )
    }

    @Test
    fun `entities Position int array is checked`() {
        val (ex, ez) = RegionCodec.chunkCoords(0, 0, 1)
        val good = nbt {
            namedIntArray("Position", intArrayOf(ex, ez))
            namedInt("Other", 5)
        }
        assertEquals(emptyList(), ChunkPosCheck.problems(RegionCodec.write(listOf(entry(1, zlib(good)))), 0, 0, "entities"))

        val bad = nbt { namedIntArray("Position", intArrayOf(5, 6)) }
        assertEquals(
            listOf("slot 1: holds chunk 5,6, expected $ex,$ez"),
            ChunkPosCheck.problems(RegionCodec.write(listOf(entry(1, zlib(bad)))), 0, 0, "entities"),
        )
    }

    @Test
    fun `missing position tags are skipped`() {
        val noPos = nbt { namedInt("Foo", 1) }
        assertEquals(emptyList(), ChunkPosCheck.problems(RegionCodec.write(listOf(entry(0, zlib(noPos)))), 0, 0, "region"))
    }

    @Test
    fun `file not matching region name pattern is not checked`() {
        val file = tmp.resolve("foo.mca")
        Files.write(file, byteArrayOf(1, 2, 3))
        assertEquals(emptyList(), ChunkPosCheck.problems(file, "region"))
    }

    @Test
    fun `kindOf classifies region and entities dirs only`() {
        assertEquals("region", ChunkPosCheck.kindOf(Paths.get("region", "r.0.0.mca")))
        assertEquals("entities", ChunkPosCheck.kindOf(Paths.get("entities", "r.0.0.mca")))
        assertNull(ChunkPosCheck.kindOf(Paths.get("poi", "r.0.0.mca")))
        assertNull(ChunkPosCheck.kindOf(Paths.get("region", "level.dat")))
    }
}
