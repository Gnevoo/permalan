// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.SnapshotBuilder
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import dev.permalan.sync.region.SameChunkTest
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class WorldPrefetchTest {
    @field:TempDir
    lateinit var tmp: Path

    private class Counting(private val to: StorageBackend) : StorageBackend by to {
        val downloads = ArrayList<String>()
        override fun download(path: String, target: Path) = download(path, target) {}
        override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
            synchronized(downloads) { downloads.add(path.substringAfterLast('/')) }
            to.download(path, target, onBytes)
        }
    }

    private val world by lazy { tmp.resolve("world") }
    private val hostPacks by lazy { tmp.resolve("host-packs") }
    private val cache by lazy { tmp.resolve("guest-cache") }
    private val cloud by lazy { Counting(LocalFolderBackend(tmp.resolve("cloud"))) }

    private fun chunk(index: Int, time: Long, blocks: Int) =
        ChunkEntry(index, time.toInt(), 2, false, SameChunkTest.chunk(time, 0, blocks))

    private fun save(time: Long, vararg blocks: Int) {
        Files.createDirectories(world)
        Files.write(world.resolve("level.dat"), "level at $time".toByteArray())
        RegionCodec.write(world.resolve("region/r.0.0.mca"), blocks.mapIndexed { i, b -> chunk(i, time, b) })
    }

    /** What the host does on each upload. */
    private fun upload(generation: Long, previous: Manifest?): Manifest {
        val out = tmp.resolve("out-$generation")
        val result = SnapshotBuilder(oldPacks = hostPacks).build(world, previous, generation, out)
        Files.createDirectories(hostPacks)
        for (pack in result.packs) {
            cloud.upload("worlds/w/packs/${pack.fileName}", pack)
            Files.copy(pack, hostPacks.resolve(pack.fileName))
        }
        cloud.writeIfMatch(head(generation), ManifestJson.toJson(result.manifest).toByteArray(), null)
        return result.manifest
    }

    private fun head(generation: Long) = "worlds/w/manifests/$generation.json"
    private fun prefetch(generation: Long, cancelled: () -> Boolean = { false }) =
        WorldPrefetch(cloud, "w", cache, 1L shl 40, cancelled).run(head(generation))

    private fun cached() = Files.list(cache.resolve("packs")).use { s -> s.map { it.fileName.toString() }.sorted().toArray().toList() }

    @Test
    fun `a guest that is up to date only downloads the last change`() {
        save(1, 1, 2, 3)
        val first = upload(1, null)
        prefetch(1)
        save(2, 1, 2, 9)
        val second = upload(2, first)
        prefetch(2)
        assertEquals(listOf("1-0.pack", "2-0.pack"), cloud.downloads)
        assertEquals(0L, prefetch(2))

        save(3, 1, 8, 9)
        upload(3, second)
        cloud.downloads.clear()
        val target = tmp.resolve("saves/World")
        WorldDownloader(cloud, "w", cache).download(head(3), target) { _, _ -> }
        assertEquals(listOf("3-0.pack"), cloud.downloads)
        assertContentEquals(Files.readAllBytes(world.resolve("level.dat")), Files.readAllBytes(target.resolve("level.dat")))
        fun hashes(root: Path) = RegionCodec.read(root.resolve("region/r.0.0.mca")).entries.map { it.contentHash() }
        assertEquals(hashes(world)[1], hashes(target)[1])
    }

    @Test
    fun `chunks that were only stored again are not uploaded`() {
        save(1, 1, 2, 3)
        val first = upload(1, null)
        save(2, 1, 2, 9)
        val second = upload(2, first)
        val before = first.regions.getValue("region/r.0.0.mca").chunks
        val after = second.regions.getValue("region/r.0.0.mca").chunks
        assertEquals(before.getValue(0).ref, after.getValue(0).ref)
        assertEquals(before.getValue(1).ref, after.getValue(1).ref)
        assertEquals("2-0.pack", after.getValue(2).ref.pack)
    }

    @Test
    fun `packs that are no longer needed go`() {
        save(1, 1)
        val first = upload(1, null)
        prefetch(1)
        save(2, 5)
        upload(2, first)
        prefetch(2)
        assertEquals(listOf("2-0.pack"), cached())
    }

    @Test
    fun `cancelled it leaves the cache as it was`() {
        save(1, 1)
        val first = upload(1, null)
        prefetch(1)
        save(2, 5)
        upload(2, first)
        assertThrows<CancellationException> { prefetch(2) { true } }
        assertEquals(listOf("1-0.pack"), cached())
        // In the middle of a pack: nothing half done stays
        assertThrows<CancellationException> { prefetch(2) { cloud.downloads.size > 1 } }
        assertEquals(listOf("1-0.pack"), cached())
    }

    @Test
    fun `the download is held back`() {
        val pace = WorldPrefetch.Pace(1_000_000L) { false }
        val from = System.nanoTime()
        repeat(3) { pace.took(100_000L) }
        val millis = (System.nanoTime() - from) / 1_000_000L
        assertTrue(millis >= 290L, "$millis ms")
        assertFalse(millis > 5_000L)
    }
}
