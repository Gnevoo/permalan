// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.sync.ChunkRef
import dev.permalan.sync.ItemRef
import dev.permalan.sync.Manifest
import dev.permalan.sync.RegionManifest
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiskNeedTest {
    private val mb = 1L shl 20
    private val gb = 1L shl 30

    private fun item(length: Int, enc: String? = null) = ItemRef("1.pack", 0, length, "hash", enc)

    private fun manifest(files: Map<String, ItemRef>, regions: Map<String, List<Int>>) = Manifest(
        generation = 1, parentGeneration = null, createdAtMillis = 0, files = files,
        regions = regions.mapValues { (_, payloads) ->
            RegionManifest(payloads.withIndex().associate { (i, size) -> i to ChunkRef(0, 2, false, item(size + 2)) })
        },
    )

    @Test
    fun `the folder is as big as the files that are written`() {
        val payloads = listOf(1, 300, 4090, 4091, 4092, 8187, 8188, 70_000)
        val region = RegionCodec.write(payloads.mapIndexed { i, size -> ChunkEntry(i, 0, 2, false, ByteArray(size)) })
        val world = manifest(mapOf("level.dat" to item(1_000)), mapOf("region/r.0.0.mca" to payloads))
        assertEquals(1_000L + region.size, DiskNeed.folderOf(world))
    }

    @Test
    fun `an empty world and an empty region`() {
        assertEquals(0L, DiskNeed.folderOf(manifest(emptyMap(), emptyMap())))
        assertEquals(8_192L, DiskNeed.folderOf(manifest(emptyMap(), mapOf("region/r.0.0.mca" to emptyList()))))
    }

    @Test
    fun `what was compressed for the cloud counts for more`() {
        assertTrue(DiskNeed.folderOf(manifest(mapOf("a.json" to item(1_000, "deflate")), emptyMap())) > 1_000L)
    }

    @Test
    fun `a small world does not need 3 GB`() {
        val needed = DiskNeed(download = 180 * mb, folder = 200 * mb).toHost(staging = 0)
        assertTrue(needed in 1_500 * mb..1_700 * mb, "$needed")
    }

    @Test
    fun `a world of 5 GB needs room for its copy and for the one that goes to the cloud`() {
        val world = DiskNeed(download = 4 * gb, folder = 5 * gb)
        assertEquals(15 * gb, world.toHost(staging = 0))
        assertEquals(10 * gb, world.toHost(staging = 5 * gb))
    }

    @Test
    fun `what is here already is not asked for twice`() {
        assertEquals(6 * gb, DiskNeed(download = 0, folder = 5 * gb).toHost(staging = 5 * gb))
        // A copy for the cloud that has become bigger than the world leaves nothing to spare.
        assertEquals(6 * gb, DiskNeed(download = 0, folder = 5 * gb).toHost(staging = 9 * gb))
    }
}
