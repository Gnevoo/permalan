// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackCompactorTest {

    @TempDir
    lateinit var tmp: Path

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Writes [blobs] sequentially into [dir]/[name] and returns their ItemRefs. */
    private fun writePack(dir: Path, name: String, blobs: List<ByteArray>): List<ItemRef> {
        Files.createDirectories(dir)
        val out = java.io.ByteArrayOutputStream()
        val refs = ArrayList<ItemRef>()
        for (b in blobs) {
            val offset = out.size().toLong()
            out.write(b)
            refs.add(ItemRef(name, offset, b.size, sha256Hex(b)))
        }
        Files.write(dir.resolve(name), out.toByteArray())
        return refs
    }

    private fun manifest(
        generation: Long,
        files: Map<String, ItemRef> = emptyMap(),
        regions: Map<String, RegionManifest> = emptyMap(),
    ) = Manifest(
        formatVersion = 1,
        generation = generation,
        parentGeneration = generation - 1,
        createdAtMillis = 123L,
        files = files,
        regions = regions,
    )

    @Test
    fun `plan returns null below dead-bytes threshold`() {
        val m = manifest(
            generation = 2,
            files = mapOf("a" to ItemRef("1-0.pack", 0, 100_000, "h")),
        )
        // 900 KB dead, ratio 0.9, but below the 1 MiB floor.
        val plan = PackCompactor.plan(m, mapOf("1-0.pack" to 1_000_000L))
        assertNull(plan)
    }

    @Test
    fun `plan returns null below minDeadRatio`() {
        val m = manifest(
            generation = 2,
            files = mapOf("a" to ItemRef("1-0.pack", 0, 7_500_000, "h")),
        )
        // 2.5 MB dead of 10 MB = 0.25 < 0.30.
        val plan = PackCompactor.plan(m, mapOf("1-0.pack" to 10_000_000L))
        assertNull(plan)
    }

    @Test
    fun `plan returns null when no candidate has low enough live ratio`() {
        // Two packs each 0.65 live: total dead ratio 0.35 >= 0.30 and dead 1.4 MB >= 1 MiB,
        // but neither pack has live/size < 0.5 -> no candidate.
        val m = manifest(
            generation = 2,
            files = mapOf(
                "a" to ItemRef("1-0.pack", 0, 1_300_000, "h1"),
                "b" to ItemRef("1-1.pack", 0, 1_300_000, "h2"),
            ),
        )
        val plan = PackCompactor.plan(
            m,
            mapOf("1-0.pack" to 2_000_000L, "1-1.pack" to 2_000_000L),
        )
        assertNull(plan)
    }

    @Test
    fun `plan picks lowest live ratio packs in order and counts distinct refs`() {
        val m = manifest(
            generation = 3,
            files = mapOf(
                "a1" to ItemRef("1-0.pack", 0, 100_000, "h1"),
                "a2" to ItemRef("1-0.pack", 0, 100_000, "h1"), // duplicate range: counted once
                "b" to ItemRef("1-1.pack", 0, 1_200_000, "h2"),
                "c" to ItemRef("0-0.pack", 0, 100_000, "h3"),
                "d" to ItemRef("2-0.pack", 0, 1_200_000, "h4"), // ratio 0.6: not a candidate
                "e" to ItemRef("3-0.pack", 0, 1_000_000, "h5"), // current generation: excluded
            ),
            regions = mapOf(
                "region/r.0.0.mca" to RegionManifest(
                    chunks = mapOf(
                        0 to ChunkRef(1, 2, false, ItemRef("0-0.pack", 100_000, 100_000, "h6")),
                    ),
                ),
            ),
        )
        val sizes = mapOf(
            "0-0.pack" to 2_000_000L,
            "1-0.pack" to 4_000_000L,
            "1-1.pack" to 4_000_000L,
            "2-0.pack" to 2_000_000L,
            "3-0.pack" to 1_000_000L,
        )
        // total = 13 MB, total live = 0.2 + 0.1 + 1.2 + 1.2 + 1.0 = 3.7 MB, dead = 9.3 MB (ratio 0.715)
        val plan = PackCompactor.plan(m, sizes)
        assertTrue(plan != null)
        // Ratios: 0-0.pack = 0.2/2 = 0.1; 1-0.pack = 0.1/4 = 0.025; 1-1.pack = 1.2/4 = 0.3.
        assertEquals(listOf("1-0.pack", "0-0.pack", "1-1.pack"), plan.packs)
        assertEquals(100_000L + 200_000L + 1_200_000L, plan.liveBytes)
        assertEquals(4_000_000L + 2_000_000L + 4_000_000L, plan.totalBytes)
        assertEquals(plan.totalBytes - plan.liveBytes, plan.deadBytes)
    }

    @Test
    fun `plan respects maxRewriteBytes and always allows the first candidate`() {
        val m = manifest(
            generation = 2,
            files = mapOf(
                "a" to ItemRef("1-0.pack", 0, 100_000, "h1"),   // ratio 0.025
                "b" to ItemRef("1-1.pack", 0, 300_000, "h2"),   // ratio 0.075
                "c" to ItemRef("1-2.pack", 0, 700_000, "h3"),   // ratio 0.175
            ),
        )
        val sizes = mapOf(
            "1-0.pack" to 4_000_000L,
            "1-1.pack" to 4_000_000L,
            "1-2.pack" to 4_000_000L,
        )
        val plan = PackCompactor.plan(m, sizes, maxRewriteBytes = 500_000L)
        assertTrue(plan != null)
        // first 100k (0.1MB) + second 300k (0.4MB <= 0.5MB); third would exceed.
        assertEquals(listOf("1-0.pack", "1-1.pack"), plan.packs)
        assertEquals(400_000L, plan.liveBytes)

        val tiny = PackCompactor.plan(m, sizes, maxRewriteBytes = 0L)
        assertTrue(tiny != null)
        assertEquals(listOf("1-0.pack"), tiny.packs)
    }

    @Test
    fun `plan excludes current-generation packs and packs missing from packSizes`() {
        // Huge dead pack missing from packSizes must not count toward the trigger.
        val m = manifest(
            generation = 5,
            files = mapOf(
                "a" to ItemRef("1-0.pack", 0, 500_000, "h1"),
                "b" to ItemRef("2-0.pack", 0, 600_000, "h2"),
            ),
        )
        val missing = mapOf(
            "1-0.pack" to 1_000_000L,
            "2-0.pack" to 1_000_000L,
        )
        assertNull(PackCompactor.plan(m, missing))

        // Current generation pack excluded from candidates even with zero live bytes.
        val cur = manifest(
            generation = 5,
            files = mapOf(
                "a" to ItemRef("5-0.pack", 0, 100_000, "h1"),
                "b" to ItemRef("5-1.pack", 0, 100_000, "h2"),
            ),
        )
        val curSizes = mapOf("5-0.pack" to 2_000_000L, "5-1.pack" to 2_000_000L)
        // dead = 1.9MB + 1.9MB = 3.8MB >= 1MiB and ratio 0.95, but only current-gen packs.
        assertNull(PackCompactor.plan(cur, curSizes))

        // Candidate non-current pack selected; current-gen pack ignored.
        val mixed = manifest(
            generation = 5,
            files = mapOf(
                "a" to ItemRef("4-0.pack", 0, 100_000, "h1"),
                "b" to ItemRef("5-0.pack", 0, 100_000, "h2"),
            ),
        )
        val mixedSizes = mapOf("4-0.pack" to 2_000_000L, "5-0.pack" to 2_000_000L)
        val plan = PackCompactor.plan(mixed, mixedSizes)
        assertTrue(plan != null)
        assertEquals(listOf("4-0.pack"), plan.packs)
    }

    @Test
    fun `apply copies each distinct blob once, remaps refs, keeps extra fields and untouched refs`() {
        val srcDir = tmp.resolve("src-packs")
        val outDir = tmp.resolve("out-packs")
        val a = ByteArray(300) { (it % 251).toByte() }
        val b = ByteArray(400) { (it * 3 % 253).toByte() }
        val c = ByteArray(500) { (it * 7 % 239).toByte() }
        val d = ByteArray(200) { (it * 11 % 241).toByte() }
        val untouched = ByteArray(50) { 7 }

        val refs1 = writePack(srcDir, "1-0.pack", listOf(a, b, c))
        val refs2 = writePack(srcDir, "1-1.pack", listOf(d))
        val refsCur = writePack(srcDir, "5-0.pack", listOf(untouched))
        val refA = refs1[0]
        val refB = refs1[1].copy(enc = "deflate", contentHash = "content-b")
        val refC = refs1[2]
        val refD = refs2[0]
        val refCur = refsCur[0]

        val m = manifest(
            generation = 5,
            files = mapOf(
                "a.dat" to refA.copy(enc = "deflate", contentHash = "content-a"),
                "a-copy.dat" to refA,       // same (pack,offset,length): copied once
                "b.dat" to refB,
                "cur.dat" to refCur,        // untouched
            ),
            regions = mapOf(
                "region/r.0.0.mca" to RegionManifest(
                    chunks = mapOf(
                        0 to ChunkRef(11, 2, false, refC),
                        1 to ChunkRef(22, 3, true, refD),
                    ),
                ),
            ),
        )

        val plan = PackCompactor.Plan(
            packs = listOf("1-0.pack", "1-1.pack"),
            liveBytes = 300L + 400L + 500L + 200L,
            deadBytes = 1000L,
            totalBytes = 2400L,
        )
        val writer = PackWriter(generation = 5, outputDir = outDir, maxPackBytes = 1L shl 20, firstSeq = 1000)
        val out = PackCompactor.apply(m, plan, LocalPackStore(srcDir), writer)
        val written = writer.close()
        assertEquals(1, written.size)
        assertEquals("5-1000.pack", written[0].fileName.toString())
        // A once (300) + B (400) + C (500) + D (200) = 1400 bytes.
        assertEquals(1400L, Files.size(written[0]))

        // Unchanged manifest metadata.
        assertEquals(m.formatVersion, out.formatVersion)
        assertEquals(m.generation, out.generation)
        assertEquals(m.parentGeneration, out.parentGeneration)
        assertEquals(m.createdAtMillis, out.createdAtMillis)
        assertEquals(m.files.keys, out.files.keys)
        assertEquals(m.regions.keys, out.regions.keys)
        assertEquals(m.regions.getValue("region/r.0.0.mca").chunks.keys, out.regions.getValue("region/r.0.0.mca").chunks.keys)

        // Untouched ref unchanged.
        assertEquals(refCur, out.files.getValue("cur.dat"))

        // Remapped refs: new pack, extra ItemRef fields and ChunkRef fields preserved.
        val outA = out.files.getValue("a.dat")
        val outACopy = out.files.getValue("a-copy.dat")
        // Same source range -> same new range; per-ref extra fields are kept via copy().
        assertEquals(outA.pack, outACopy.pack)
        assertEquals(outA.offset, outACopy.offset)
        assertEquals(outA.length, outACopy.length)
        assertEquals(outA.hash, outACopy.hash)
        assertNull(outACopy.enc)
        assertNull(outACopy.contentHash)
        assertEquals("5-1000.pack", outA.pack)
        assertEquals(refA.hash, outA.hash)
        assertEquals("deflate", outA.enc)
        assertEquals("content-a", outA.contentHash)
        val outB = out.files.getValue("b.dat")
        assertEquals("5-1000.pack", outB.pack)
        assertEquals("deflate", outB.enc)
        assertEquals("content-b", outB.contentHash)
        assertNotEquals(outA.offset, outB.offset)

        val chunks = out.regions.getValue("region/r.0.0.mca").chunks
        val outC = chunks.getValue(0)
        val outD = chunks.getValue(1)
        assertEquals(11, outC.timestamp)
        assertEquals(2, outC.compressionType)
        assertEquals(false, outC.external)
        assertEquals(refC.hash, outC.ref.hash)
        assertEquals("5-1000.pack", outC.ref.pack)
        assertEquals(22, outD.timestamp)
        assertEquals(3, outD.compressionType)
        assertEquals(true, outD.external)
        assertEquals(refD.hash, outD.ref.hash)
        assertEquals("5-1000.pack", outD.ref.pack)

        // Blobs read from the new packs are byte-identical to the original blobs.
        val srcStore = LocalPackStore(srcDir)
        val outStore = LocalPackStore(outDir)
        assertContentEquals(srcStore.read(refA.copy(enc = null, contentHash = null)), outStore.read(outA))
        assertContentEquals(srcStore.read(refB), outStore.read(outB))
        assertContentEquals(srcStore.read(refC), outStore.read(outC.ref))
        assertContentEquals(srcStore.read(refD), outStore.read(outD.ref))

        // Compacted refs point into the new pack; the untouched ref keeps its old pack.
        assertEquals(setOf("5-0.pack", "5-1000.pack"), PackCache.referencedPacks(out))
        assertEquals("5-0.pack", out.files.getValue("cur.dat").pack)
    }
}
