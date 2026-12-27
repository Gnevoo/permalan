// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackCacheTest {

    @TempDir
    lateinit var tmp: Path

    private fun manifest(
        files: Map<String, ItemRef> = emptyMap(),
        regions: Map<String, RegionManifest> = emptyMap(),
    ) = Manifest(
        formatVersion = 1,
        generation = 1,
        parentGeneration = null,
        createdAtMillis = 0L,
        files = files,
        regions = regions,
    )

    @Test
    fun `referencedPacks collects non-empty file and chunk refs`() {
        val m = manifest(
            files = mapOf(
                "level.dat" to ItemRef("1-0.pack", 0, 100, "h1"),
                "empty.dat" to ItemRef("1-1.pack", 0, 0, "h2"),
            ),
            regions = mapOf(
                "region/r.0.0.mca" to RegionManifest(
                    chunks = mapOf(
                        0 to ChunkRef(1, 2, false, ItemRef("1-0.pack", 100, 256, "h3")),
                        1 to ChunkRef(1, 2, false, ItemRef("2-0.pack", 0, 512, "h4")),
                        2 to ChunkRef(1, 2, false, ItemRef("2-1.pack", 0, 0, "h5")),
                    ),
                ),
            ),
        )
        assertEquals(setOf("1-0.pack", "2-0.pack"), PackCache.referencedPacks(m))
    }

    @Test
    fun `referencedPacks is empty for manifest with only empty refs`() {
        val m = manifest(
            files = mapOf("empty.dat" to ItemRef("1-0.pack", 0, 0, "h")),
            regions = mapOf(
                "region/r.0.0.mca" to RegionManifest(
                    chunks = mapOf(0 to ChunkRef(1, 2, false, ItemRef("1-1.pack", 0, 0, "h"))),
                ),
            ),
        )
        assertTrue(PackCache.referencedPacks(m).isEmpty())
    }

    @Test
    fun `prune keeps referenced packs, deletes others, ignores non-pack and dot files`() {
        val dir = tmp.resolve("packs")
        Files.createDirectories(dir)
        val m = manifest(
            files = mapOf("level.dat" to ItemRef("1-0.pack", 0, 100, "h1")),
            regions = mapOf(
                "region/r.0.0.mca" to RegionManifest(
                    chunks = mapOf(0 to ChunkRef(1, 2, false, ItemRef("2-0.pack", 0, 50, "h2"))),
                ),
            ),
        )
        Files.write(dir.resolve("1-0.pack"), ByteArray(100))
        Files.write(dir.resolve("2-0.pack"), ByteArray(50))
        Files.write(dir.resolve("0-0.pack"), ByteArray(30))
        Files.write(dir.resolve("9-9.pack"), ByteArray(70))
        dir.resolve("notes.txt").writeText("keep me")
        Files.write(dir.resolve(".tmp-1-0.pack-abc"), ByteArray(20))
        Files.write(dir.resolve(".hidden.pack"), ByteArray(10))

        val freed = PackCache.prune(dir, m)

        assertEquals(100L, freed)
        assertTrue(Files.isRegularFile(dir.resolve("1-0.pack")))
        assertTrue(Files.isRegularFile(dir.resolve("2-0.pack")))
        assertFalse(Files.exists(dir.resolve("0-0.pack")))
        assertFalse(Files.exists(dir.resolve("9-9.pack")))
        assertTrue(Files.isRegularFile(dir.resolve("notes.txt")))
        assertTrue(Files.isRegularFile(dir.resolve(".tmp-1-0.pack-abc")))
        assertTrue(Files.isRegularFile(dir.resolve(".hidden.pack")))
    }

    @Test
    fun `prune returns 0 for missing or empty dir and never throws`() {
        val m = manifest()
        assertEquals(0L, PackCache.prune(tmp.resolve("does-not-exist"), m))
        val dir = tmp.resolve("empty")
        Files.createDirectories(dir)
        assertEquals(0L, PackCache.prune(dir, m))
    }
}
