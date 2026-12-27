// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/** Files that have not changed since the last copy are not read again, and that never changes the result. */
class FileStampsTest {
    @field:TempDir
    lateinit var tmp: Path

    private val world: Path get() = tmp.resolve("world")

    private fun region(name: String, seed: Int, chunks: Int = 40) = RegionCodec.write(
        world.resolve("region").also(Files::createDirectories).resolve(name),
        (0 until chunks).map { ChunkEntry(it, 1000 + seed, 2, false, Random(seed * 1000 + it).nextBytes(500 + it)) },
    )

    private fun materialized(manifest: Manifest, packs: Path, name: String): Path =
        tmp.resolve(name).also { WorldMaterializer.materialize(manifest, it, LocalPackStore(packs)) }

    private fun assertSameWorld(copy: Path) {
        val files = Files.walk(world).use { s -> s.filter(Files::isRegularFile).map { world.relativize(it).toString() }.toList() }
        assertEquals(files.size, Files.walk(copy).use { s -> s.filter(Files::isRegularFile).count() }.toInt())
        for (f in files) {
            if (f.endsWith(".mca")) {
                assertEquals(RegionCodec.read(world.resolve(f)).entries.map { it.index to it.contentHash() }, RegionCodec.read(copy.resolve(f)).entries.map { it.index to it.contentHash() }, f)
            } else {
                assertContentEquals(Files.readAllBytes(world.resolve(f)), Files.readAllBytes(copy.resolve(f)), f)
            }
        }
    }

    @Test
    fun `only changed files are stored and the copy is the whole world`() {
        for (i in 0 until 9) region("r.$i.0.mca", i)
        Files.writeString(world.resolve("level.dat"), "one")
        Files.writeString(world.resolve("icon.txt"), "same")
        val packs = tmp.resolve("packs")
        val first = SnapshotBuilder().build(world, null, 1, packs)

        region("r.4.0.mca", 77)
        Files.delete(world.resolve("region/r.5.0.mca"))
        region("r.9.0.mca", 9)
        Files.writeString(world.resolve("level.dat"), "other")
        val second = SnapshotBuilder().build(world, first.manifest, 2, packs, known = first.stamps)
        assertEquals(80, second.stats.chunksChanged)
        assertEquals(9 * 40, second.stats.chunksTotal)
        assertEquals(1, second.stats.filesChanged)
        assertSameWorld(materialized(second.manifest, packs, "second"))
        assertEquals(SnapshotBuilder().build(world, first.manifest, 2, tmp.resolve("again")).manifest.regions, second.manifest.regions)

        val third = SnapshotBuilder().build(world, second.manifest, 3, packs, known = second.stamps)
        assertEquals(0, third.stats.chunksChanged + third.stats.filesChanged)
        assertTrue(third.packs.isEmpty())
        assertEquals(second.manifest.regions, third.manifest.regions)
        assertEquals(second.manifest.files, third.manifest.files)
    }

    /** Of a disk that only knows whole seconds, so that a slow computer does not spoil the test. */
    private fun justNow() = FileTime.fromMillis((System.currentTimeMillis() / 1000 + 1) * 1000)

    @Test
    fun `a file that is written twice in the same moment is read again`() {
        val file = world.resolve("region/r.0.0.mca")
        val time = justNow()
        region("r.0.0.mca", 1)
        Files.setLastModifiedTime(file, time)
        val packs = tmp.resolve("packs")
        val first = SnapshotBuilder().build(world, null, 1, packs)
        region("r.0.0.mca", 2)
        Files.setLastModifiedTime(file, time)
        val second = SnapshotBuilder().build(world, first.manifest, 2, packs, known = first.stamps)
        assertEquals(40, second.stats.chunksChanged)
        assertSameWorld(materialized(second.manifest, packs, "second"))
    }

    @Test
    fun `what is known of another copy is not used`() {
        region("r.0.0.mca", 1)
        val file = world.resolve("region/r.0.0.mca")
        val time = Files.getLastModifiedTime(file)
        val packs = tmp.resolve("packs")
        val first = SnapshotBuilder().build(world, null, 1, packs)
        region("r.0.0.mca", 2)
        Files.setLastModifiedTime(file, FileTime.fromMillis(time.toMillis()))
        // An upload that failed: its stamps are those of a copy that never came to be the previous one.
        val lost = SnapshotBuilder().build(world, null, 2, tmp.resolve("lost"))
        val next = SnapshotBuilder().build(world, first.manifest, 3, packs, known = lost.stamps)
        assertEquals(40, next.stats.chunksChanged)
        assertSameWorld(materialized(next.manifest, packs, "next"))
    }

    @Test
    fun `a damaged pack is still told by its name when several files are written at once`() {
        for (i in 0 until 9) region("r.$i.0.mca", i)
        val packs = tmp.resolve("packs")
        val made = SnapshotBuilder().build(world, null, 1, packs)
        val pack = packs.resolve("1-0.pack")
        val bytes = Files.readAllBytes(pack)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        Files.write(pack, bytes)
        assertEquals("1-0.pack", assertFailsWith<BlobHashMismatchException> { materialized(made.manifest, packs, "bad") }.pack)
    }

    @Test
    fun `results come in order and the first failure ends it`() {
        val seen = ArrayList<Int>()
        Parallel.inOrder((0 until 50).toList(), { Thread.sleep(Random.nextLong(3)); it * 2 }) { i, r -> assertEquals(i * 2, r); seen.add(i) }
        assertEquals((0 until 50).toList(), seen)
        seen.clear()
        assertFailsWith<IllegalStateException> { Parallel.inOrder((0 until 50).toList(), { check(it != 20); it }) { i, _ -> seen.add(i) } }
        assertEquals((0 until 20).toList(), seen)
    }

    @Test
    fun `a chunk that is only stored at another time is not stored again`() {
        fun chunk(i: Int, time: Long, blocks: Int) = ChunkEntry(i, time.toInt(), 2, false, dev.permalan.sync.region.SameChunkTest.chunk(time, time, blocks))
        fun save(folder: String, chunks: List<ChunkEntry>) = RegionCodec.write(world.resolve(folder).also(Files::createDirectories).resolve("r.0.0.mca"), chunks)
        val packs = tmp.resolve("packs")
        for (f in listOf("region", "entities")) save(f, (0 until 20).map { chunk(it, 100, it) })
        val first = SnapshotBuilder().build(world, null, 1, packs)

        for (f in listOf("region", "entities")) save(f, (0 until 20).map { chunk(it, 900, if (it == 7) 99 else it) })
        val again = SnapshotBuilder(oldPacks = packs).build(world, first.manifest, 2, tmp.resolve("packs2"))
        assertEquals(1 + 20, again.stats.chunksChanged, "one chunk of blocks, and creatures are not looked into")
        val blocks = again.manifest.regions.getValue("region/r.0.0.mca").chunks
        for ((i, c) in blocks) assertEquals(if (i == 7) "2-0.pack" else "1-0.pack", c.ref.pack)

        // Without the earlier packs there is nothing to compare with.
        val alone = SnapshotBuilder(oldPacks = tmp.resolve("nowhere")).build(world, first.manifest, 2, tmp.resolve("packs3"))
        assertEquals(40, alone.stats.chunksChanged)
    }
}
