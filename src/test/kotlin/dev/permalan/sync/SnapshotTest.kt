// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnapshotTest {

    @TempDir
    lateinit var tmp: Path

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun randomBytes(rng: Random, size: Int) = rng.nextBytes(size)

    private fun randomChunks(rng: Random, count: Int): List<ChunkEntry> {
        val indexes = (0 until 1024).shuffled(rng).take(count).sorted()
        return indexes.map { index ->
            ChunkEntry(
                index = index,
                timestamp = rng.nextInt(1, Int.MAX_VALUE),
                compressionType = rng.nextInt(1, 5),
                external = false,
                payload = randomBytes(rng, rng.nextInt(50, 3000)),
            )
        }
    }

    private fun writeFile(path: Path, bytes: ByteArray) {
        path.parent?.let { Files.createDirectories(it) }
        Files.write(path, bytes)
    }

    private class FakeWorld(
        val dir: Path,
        val r00Entries: List<ChunkEntry>,
        val dimEntries: List<ChunkEntry>,
        val entitiesEntries: List<ChunkEntry>,
        val levelDat: ByteArray,
        val aDat: ByteArray,
        val raidsDat: ByteArray,
        val mcc: ByteArray,
    )

    private fun createFakeWorld(dir: Path, rng: Random): FakeWorld {
        Files.createDirectories(dir)
        val levelDat = randomBytes(rng, 3000)
        val aDat = randomBytes(rng, 500)
        val raidsDat = randomBytes(rng, 800)
        val mcc = randomBytes(rng, 200)
        val r00 = randomChunks(rng, 30)
        val dim = randomChunks(rng, 5)
        val entities = randomChunks(rng, 3)

        writeFile(dir.resolve("level.dat"), levelDat)
        writeFile(dir.resolve("playerdata/a.dat"), aDat)
        writeFile(dir.resolve("data/raids.dat"), raidsDat)
        writeFile(dir.resolve("session.lock"), randomBytes(rng, 100))
        writeFile(dir.resolve("foo.tmp"), randomBytes(rng, 100))
        writeFile(dir.resolve("data/lootr/1/1b/tmp_1b291948-ac4b-4773-83b7-063085beba58.dat"), randomBytes(rng, 100))
        writeFile(dir.resolve("permalan/state.json"), "{\"x\":1}".toByteArray())
        writeFile(dir.resolve("data/DistantHorizons.sqlite"), randomBytes(rng, 300))
        writeFile(dir.resolve("data/DistantHorizons.sqlite-wal"), randomBytes(rng, 300))
        writeFile(dir.resolve("DIM-1/data/DistantHorizons.sqlite-shm"), randomBytes(rng, 300))
        writeFile(dir.resolve("voxy/0a1b/storage/000005.sst"), randomBytes(rng, 300))
        writeFile(dir.resolve("region/c.5.5.mcc"), mcc)
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), r00)
        RegionCodec.write(dir.resolve("DIM-1/region/r.-1.0.mca"), dim)
        RegionCodec.write(dir.resolve("entities/r.0.0.mca"), entities)

        return FakeWorld(dir, r00, dim, entities, levelDat, aDat, raidsDat, mcc)
    }

    private fun assertMaterializedMatches(manifest: Manifest, worldDir: Path, targetDir: Path, source: BlobSource) {
        WorldMaterializer.materialize(manifest, targetDir, source)
        val scan = WorldScanner.scan(worldDir)
        for (rel in scan.looseFiles) {
            val expected = Files.readAllBytes(worldDir.resolve(rel))
            val actual = Files.readAllBytes(targetDir.resolve(rel))
            assertTrue(expected.contentEquals(actual), "Loose file differs: $rel")
        }
        for (rel in scan.regionFiles) {
            val expected = RegionCodec.read(worldDir.resolve(rel)).entries
            val actual = RegionCodec.read(targetDir.resolve(rel)).entries
            assertEquals(expected, actual, "Region entries differ: $rel")
        }
        // No extra files were materialized.
        val materialized = WorldScanner.scan(targetDir)
        assertEquals(scan.looseFiles, materialized.looseFiles)
        assertEquals(scan.regionFiles, materialized.regionFiles)
    }

    @Test
    fun `gen1 scan materialize and stats`() {
        val rng = Random(42)
        val world = createFakeWorld(tmp.resolve("world"), rng)
        val packs = tmp.resolve("packs")
        val result = SnapshotBuilder().build(world.dir, null, 1, packs, nowMillis = 1000L)
        val m = result.manifest

        assertEquals(1, m.formatVersion)
        assertEquals(1L, m.generation)
        assertNull(m.parentGeneration)
        assertEquals(1000L, m.createdAtMillis)

        assertEquals(
            listOf("data/raids.dat", "level.dat", "playerdata/a.dat", "region/c.5.5.mcc"),
            m.files.keys.toList(),
        )
        assertEquals(
            listOf("DIM-1/region/r.-1.0.mca", "entities/r.0.0.mca", "region/r.0.0.mca"),
            m.regions.keys.toList(),
        )
        assertEquals(30, m.regions["region/r.0.0.mca"]!!.chunks.size)
        assertEquals(5, m.regions["DIM-1/region/r.-1.0.mca"]!!.chunks.size)
        assertEquals(3, m.regions["entities/r.0.0.mca"]!!.chunks.size)

        val stats = result.stats
        assertEquals(4, stats.filesTotal)
        assertEquals(4, stats.filesChanged)
        assertEquals(38, stats.chunksTotal)
        assertEquals(38, stats.chunksChanged)
        assertEquals(emptyList(), stats.warnings)
        val expectedBytes = world.levelDat.size + world.aDat.size + world.raidsDat.size + world.mcc.size +
            world.r00Entries.sumOf { it.payload.size } +
            world.dimEntries.sumOf { it.payload.size } +
            world.entitiesEntries.sumOf { it.payload.size }
        assertEquals(expectedBytes.toLong(), stats.bytesWritten)
        assertTrue(result.packs.isNotEmpty())
        for (p in result.packs) {
            assertEquals(1L.toString(), p.fileName.toString().substringBefore('-'))
            assertTrue(Files.exists(p))
        }

        val target = tmp.resolve("out1")
        assertMaterializedMatches(m, world.dir, target, LocalPackStore(packs))
    }

    @Test
    fun `materialize rejects non-empty target`() {
        val rng = Random(7)
        val world = createFakeWorld(tmp.resolve("world-ne"), rng)
        val packs = tmp.resolve("packs-ne")
        val result = SnapshotBuilder().build(world.dir, null, 1, packs, nowMillis = 1L)
        val target = tmp.resolve("nonempty")
        Files.createDirectories(target)
        Files.write(target.resolve("existing.txt"), byteArrayOf(1))
        assertFailsWith<IllegalArgumentException> {
            WorldMaterializer.materialize(result.manifest, target, LocalPackStore(packs))
        }
    }

    @Test
    fun `gen2 incremental build and materialize`() {
        val rng = Random(1234)
        val world = createFakeWorld(tmp.resolve("world2"), rng)
        val packs = tmp.resolve("packs2")
        val builder = SnapshotBuilder()
        val gen1 = builder.build(world.dir, null, 1, packs, nowMillis = 1000L)

        // Change 1 byte in one chunk payload of region/r.0.0.mca.
        val r00Path = world.dir.resolve("region/r.0.0.mca")
        val originalR00 = RegionCodec.read(r00Path).entries
        var changedPayloadSize = 0
        val changedIndex = originalR00[5].index
        val modifiedR00 = originalR00.map { entry ->
            if (entry.index == changedIndex) {
                val payload = entry.payload.copyOf()
                payload[0] = (payload[0].toInt() xor 0x5A).toByte()
                changedPayloadSize = payload.size
                entry.copy(payload = payload)
            } else {
                entry
            }
        }
        RegionCodec.write(r00Path, modifiedR00)

        // Rewrite playerdata/a.dat, delete data/raids.dat, add playerdata/b.dat.
        val newADat = randomBytes(rng, 600)
        writeFile(world.dir.resolve("playerdata/a.dat"), newADat)
        Files.delete(world.dir.resolve("data/raids.dat"))
        val newBDat = randomBytes(rng, 350)
        writeFile(world.dir.resolve("playerdata/b.dat"), newBDat)

        // Remove 1 chunk from entities/r.0.0.mca.
        val entitiesPath = world.dir.resolve("entities/r.0.0.mca")
        val originalEntities = RegionCodec.read(entitiesPath).entries
        val remainingEntities = originalEntities.drop(1)
        RegionCodec.write(entitiesPath, remainingEntities)

        val gen2 = builder.build(world.dir, gen1.manifest, 2, packs, nowMillis = 2000L)
        val m2 = gen2.manifest
        assertEquals(2L, m2.generation)
        assertEquals(1L, m2.parentGeneration)
        assertEquals(2000L, m2.createdAtMillis)

        val stats = gen2.stats
        assertEquals(1, stats.chunksChanged)
        assertEquals(2, stats.filesChanged)
        assertEquals(37, stats.chunksTotal)
        assertEquals(4, stats.filesTotal)
        assertEquals((changedPayloadSize + newADat.size + newBDat.size).toLong(), stats.bytesWritten)
        assertEquals(emptyList(), stats.warnings)

        // Unchanged chunks' ItemRefs point to gen1 packs.
        val gen2R00 = m2.regions["region/r.0.0.mca"]!!.chunks
        for ((index, chunk) in gen2R00) {
            val old = gen1.manifest.regions["region/r.0.0.mca"]!!.chunks[index]!!
            if (index == changedIndex) {
                assertEquals("2-0.pack", chunk.ref.pack)
                assertTrue(chunk.ref.hash != old.ref.hash)
            } else {
                assertEquals(old.ref, chunk.ref)
                assertEquals("1-0.pack", chunk.ref.pack)
            }
        }
        assertEquals(gen1.manifest.files["level.dat"], m2.files["level.dat"])
        assertEquals("1-0.pack", m2.files["level.dat"]!!.pack)
        assertEquals("2-0.pack", m2.files["playerdata/a.dat"]!!.pack)
        assertEquals("2-0.pack", m2.files["playerdata/b.dat"]!!.pack)
        assertTrue("data/raids.dat" !in m2.files)

        val gen2Entities = m2.regions["entities/r.0.0.mca"]!!.chunks
        assertEquals(2, gen2Entities.size)
        for (entry in remainingEntities) {
            val old = gen1.manifest.regions["entities/r.0.0.mca"]!!.chunks[entry.index]!!
            assertEquals(old.ref, gen2Entities[entry.index]!!.ref)
            assertEquals("1-0.pack", gen2Entities[entry.index]!!.ref.pack)
        }

        val target = tmp.resolve("out2")
        assertMaterializedMatches(m2, world.dir, target, LocalPackStore(packs))
        assertTrue(Files.notExists(target.resolve("data/raids.dat")))
        assertEquals(2, RegionCodec.read(target.resolve("entities/r.0.0.mca")).entries.size)
    }

    @Test
    fun `manifest json round trip`() {
        val rng = Random(99)
        val world = createFakeWorld(tmp.resolve("world-json"), rng)
        val packs = tmp.resolve("packs-json")
        val gen1 = SnapshotBuilder().build(world.dir, null, 1, packs, nowMillis = 111L)
        val gen2 = SnapshotBuilder().build(world.dir, gen1.manifest, 2, packs, nowMillis = 222L)

        val json1 = ManifestJson.toJson(gen1.manifest)
        assertTrue(!json1.contains("\n"), "Pretty printing must be off")
        assertEquals(gen1.manifest, ManifestJson.fromJson(json1))

        val json2 = ManifestJson.toJson(gen2.manifest)
        assertEquals(gen2.manifest, ManifestJson.fromJson(json2))
        val parsed = ManifestJson.fromJson(json2)
        assertNotNull(parsed.regions["region/r.0.0.mca"]!!.chunks[changedSampleIndex(gen2.manifest)])
    }

    private fun changedSampleIndex(m: Manifest): Int = m.regions["region/r.0.0.mca"]!!.chunks.keys.first()

    @Test
    fun `pack writer rollover and oversized blob`() {
        val dir = tmp.resolve("pw")
        val writer = PackWriter(generation = 5, outputDir = dir, maxPackBytes = 10_000)
        val blobs = List(5) { i -> ByteArray(4_000) { (i * 31 + it).toByte() } }
        val refs = blobs.mapIndexed { i, b -> writer.add(b, sha256Hex(b)) }
        val packs = writer.close()
        assertEquals(3, packs.size)
        assertEquals(listOf("5-0.pack", "5-1.pack", "5-2.pack"), packs.map { it.fileName.toString() })
        assertEquals(listOf("5-0.pack", "5-0.pack", "5-1.pack", "5-1.pack", "5-2.pack"), refs.map { it.pack })
        assertEquals(listOf(0L, 4000L, 0L, 4000L, 0L), refs.map { it.offset })
        assertEquals(listOf(4000, 4000, 4000, 4000, 4000), refs.map { it.length })
        assertEquals(8000L, Files.size(dir.resolve("5-0.pack")))
        assertEquals(8000L, Files.size(dir.resolve("5-1.pack")))
        assertEquals(4000L, Files.size(dir.resolve("5-2.pack")))
        val store = LocalPackStore(dir)
        for (i in blobs.indices) {
            assertTrue(store.read(refs[i]).contentEquals(blobs[i]))
        }

        // Oversized blob gets its own pack; following blob starts a new pack.
        val dir2 = tmp.resolve("pw2")
        val writer2 = PackWriter(generation = 7, outputDir = dir2, maxPackBytes = 10_000)
        val big = ByteArray(25_000) { (it % 251).toByte() }
        val small = ByteArray(100) { it.toByte() }
        val bigRef = writer2.add(big, sha256Hex(big))
        val smallRef = writer2.add(small, sha256Hex(small))
        val packs2 = writer2.close()
        assertEquals(2, packs2.size)
        assertEquals("7-0.pack", bigRef.pack)
        assertEquals(0L, bigRef.offset)
        assertEquals(25_000, bigRef.length)
        assertEquals("7-1.pack", smallRef.pack)
        assertEquals(25_000L, Files.size(dir2.resolve("7-0.pack")))
        assertEquals(100L, Files.size(dir2.resolve("7-1.pack")))
    }

    @Test
    fun `local pack store detects corrupted byte`() {
        val dir = tmp.resolve("store")
        val writer = PackWriter(generation = 9, outputDir = dir)
        val blob = ByteArray(256) { (it + 1).toByte() }
        val ref = writer.add(blob, sha256Hex(blob))
        writer.close()

        val store = LocalPackStore(dir)
        assertTrue(store.read(ref).contentEquals(blob))

        val packPath = dir.resolve(ref.pack)
        val bytes = Files.readAllBytes(packPath)
        bytes[10] = (bytes[10].toInt() xor 0xFF).toByte()
        Files.write(packPath, bytes)

        assertFailsWith<IllegalStateException> { store.read(ref) }
    }
}
