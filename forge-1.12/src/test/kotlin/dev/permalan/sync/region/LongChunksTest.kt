// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import net.minecraft.world.chunk.storage.RegionFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Chunks of more than 255 sectors, which Forge 1.12.2 writes in the region file itself: checked against its own code. */
class LongChunksTest {
    private val random = Random(7)

    // Noise does not get smaller when it is compressed: 255 sectors and one byte more or less, and far more
    private val chunks = mapOf(0 to 500, 5 to 1_600_000, 6 to 255 * 4096 - 700, 7 to 256 * 4096, 40 to 9_000, 1023 to 3_000_000)
        .mapValues { (_, size) -> random.nextBytes(size) }

    private fun play(file: Path, use: (RegionFile) -> Unit) = RegionFile(file.toFile()).let {
        try {
            use(it)
        } finally {
            it.close()
        }
    }

    private fun check(file: Path, expected: Map<Int, ByteArray>) = play(file) { region ->
        for ((index, content) in expected) {
            assertContentEquals(content, region.getChunkDataInputStream(index % 32, index / 32)!!.use { it.readBytes() }, "chunk $index")
        }
    }

    @Test
    fun `what the game writes comes back the same`(@TempDir dir: Path) {
        val played = dir.resolve("r.0.0.mca")
        play(played) { region ->
            for ((index, content) in chunks) region.getChunkDataOutputStream(index % 32, index / 32)!!.use { it.write(content) }
        }

        val read = RegionCodec.read(played)
        assertEquals(emptyList(), read.warnings)
        assertEquals(chunks.keys.sorted(), read.entries.map { it.index })

        val downloaded = dir.resolve("r.0.1.mca")
        RegionCodec.write(downloaded, read.entries)
        assertEquals(read, RegionCodec.read(downloaded))
        check(downloaded, chunks)

        // And it can go on being played: nothing may land on top of another chunk
        val changed = mapOf(5 to random.nextBytes(2_000_000), 40 to random.nextBytes(100), 41 to random.nextBytes(1_300_000))
        play(downloaded) { region ->
            for ((index, content) in changed) region.getChunkDataOutputStream(index % 32, index / 32)!!.use { it.write(content) }
        }
        check(downloaded, chunks + changed)
    }

    @Test
    fun `every size around the limit is read by the game`(@TempDir dir: Path) {
        for (size in 255 * 4096 - 8..255 * 4096 + 8) {
            val file = dir.resolve("r.$size.0.mca")
            val content = random.nextBytes(size)
            val stored = java.io.ByteArrayOutputStream().also { out ->
                java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.NO_COMPRESSION)).use { it.write(content) }
            }.toByteArray()
            // The stored size grows a little: bring it back to the one wanted
            val exact = random.nextBytes(size - (stored.size - size)).let { data ->
                data to java.io.ByteArrayOutputStream().also { out ->
                    java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.NO_COMPRESSION)).use { it.write(data) }
                }.toByteArray()
            }
            val entries = listOf(ChunkEntry(3, 1, 2, false, exact.second), ChunkEntry(4, 1, 2, false, stored))
            RegionCodec.write(file, entries)
            assertEquals(entries, RegionCodec.read(file).entries)
            check(file, mapOf(3 to exact.first, 4 to content))
            Files.delete(file)
        }
    }
}
