// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import kotlin.io.path.writeText
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.util.zip.DeflaterOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StagingMirrorTest {

    @TempDir
    lateinit var tmp: Path

    @AfterEach
    fun resetHook() {
        StagingMirror.afterCopyHook = null
    }

    @Test
    fun `first mirror copies all and skips session lock`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        Files.createDirectories(world.resolve("playerdata"))

        val levelBytes = byteArrayOf(1, 2, 3, 4, 5)
        val regionBytes = byteArrayOf(10, 20, 30)
        val playerBytes = byteArrayOf(42, 43)
        Files.write(world.resolve("level.dat"), levelBytes)
        Files.write(world.resolve("region/r.0.0.mca"), regionBytes)
        Files.write(world.resolve("playerdata/a.dat"), playerBytes)
        Files.write(world.resolve("session.lock"), byteArrayOf(9, 9, 9))
        Files.createDirectories(world.resolve("voxy/0a1b/storage"))
        Files.write(world.resolve("voxy/0a1b/storage/LOCK"), byteArrayOf(9))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(3, stats.copied)
        assertEquals(0, stats.deleted)
        assertEquals(0, stats.unchanged)
        assertEquals((levelBytes.size + regionBytes.size + playerBytes.size).toLong(), stats.bytesCopied)
        assertTrue(Files.readAllBytes(staging.resolve("level.dat")).contentEquals(levelBytes))
        assertTrue(Files.readAllBytes(staging.resolve("region/r.0.0.mca")).contentEquals(regionBytes))
        assertTrue(Files.readAllBytes(staging.resolve("playerdata/a.dat")).contentEquals(playerBytes))
        assertTrue(Files.notExists(staging.resolve("session.lock")))
    }

    @Test
    fun `second mirror with no changes copies zero`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("data"))
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2, 3))
        Files.write(world.resolve("data/raids.dat"), byteArrayOf(4, 5, 6, 7))

        StagingMirror.mirror(world, staging)
        val second = StagingMirror.mirror(world, staging)

        assertEquals(0, second.copied)
        assertEquals(0, second.deleted)
        assertEquals(2, second.unchanged)
        assertEquals(0L, second.bytesCopied)
    }

    @Test
    fun `modified file is copied`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world)
        val level = world.resolve("level.dat")
        val other = world.resolve("other.dat")
        Files.write(level, byteArrayOf(1, 2, 3))
        Files.write(other, byteArrayOf(8, 9))

        StagingMirror.mirror(world, staging)

        val updated = byteArrayOf(1, 2, 3, 4, 5, 6)
        Files.write(level, updated)
        val oldTime = Files.getLastModifiedTime(level).toMillis()
        Files.setLastModifiedTime(level, FileTime.fromMillis(oldTime + 2_000L))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(1, stats.copied)
        assertEquals(0, stats.deleted)
        assertEquals(1, stats.unchanged)
        assertEquals(updated.size.toLong(), stats.bytesCopied)
        assertTrue(Files.readAllBytes(staging.resolve("level.dat")).contentEquals(updated))
    }

    @Test
    fun `deleted file and empty dir are removed`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("extra/sub"))
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2))
        Files.write(world.resolve("extra/sub/old.dat"), byteArrayOf(3, 4, 5))

        StagingMirror.mirror(world, staging)
        assertTrue(Files.exists(staging.resolve("extra/sub/old.dat")))

        Files.delete(world.resolve("extra/sub/old.dat"))
        Files.delete(world.resolve("extra/sub"))
        Files.delete(world.resolve("extra"))

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(0, stats.copied)
        assertEquals(1, stats.deleted)
        assertEquals(1, stats.unchanged)
        assertTrue(Files.notExists(staging.resolve("extra/sub/old.dat")))
        assertTrue(Files.notExists(staging.resolve("extra/sub")))
        assertTrue(Files.notExists(staging.resolve("extra")))
        assertTrue(Files.exists(staging.resolve("level.dat")))
    }

    @Test
    fun `temp file renamed during the copy reaches staging`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("data"))
        val chest = world.resolve("data/chest.dat")
        val temp = world.resolve("data/tmp_1.dat")
        Files.write(chest, byteArrayOf(1))
        Files.write(temp, byteArrayOf(2, 2))

        // The rename lands right after the old file was copied.
        StagingMirror.afterCopyHook = { path, _ ->
            if (path == chest && Files.exists(temp)) Files.move(temp, chest, StandardCopyOption.REPLACE_EXISTING)
        }
        StagingMirror.mirror(world, staging)

        assertTrue(Files.readAllBytes(staging.resolve("data/chest.dat")).contentEquals(byteArrayOf(2, 2)))
        assertTrue(Files.notExists(staging.resolve("data/tmp_1.dat")))
    }

    @Test
    fun `new file renamed into place during the copy reaches staging`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("data"))
        Files.write(world.resolve("data/a.dat"), byteArrayOf(1))
        val temp = world.resolve("data/tmp_2.dat")
        Files.write(temp, byteArrayOf(3))

        StagingMirror.afterCopyHook = { _, _ ->
            if (Files.exists(temp)) Files.move(temp, world.resolve("data/new.dat"))
        }
        StagingMirror.mirror(world, staging)

        assertTrue(Files.readAllBytes(staging.resolve("data/new.dat")).contentEquals(byteArrayOf(3)))
    }

    // ---- B53 helpers ----

    private fun nbt(build: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeByte(10) // root: TAG_Compound
        data.writeUTF("")
        data.build()
        data.writeByte(0)
        data.flush()
        return out.toByteArray()
    }

    /** Region chunk NBT for chunk (x, z), with an extra nested compound to exercise skipping. */
    private fun chunkNbt(x: Int, z: Int): ByteArray = nbt {
        writeByte(3); writeUTF("xPos"); writeInt(x)
        writeByte(3); writeUTF("zPos"); writeInt(z)
        writeByte(10); writeUTF("nested")
        writeByte(4); writeUTF("seed"); writeLong(7L)
        writeByte(0)
    }

    private fun zlib(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun chunkEntry(index: Int, x: Int, z: Int): ChunkEntry =
        ChunkEntry(index, 0, 2, false, zlib(chunkNbt(x, z)))

    private fun regionBytes(vararg entries: ChunkEntry): ByteArray = RegionCodec.write(entries.toList())

    private fun swappedRegion(): ByteArray = regionBytes(
        chunkEntry(0, 1, 0), // slot 0 holds chunk (1,0), expected (0,0)
        chunkEntry(1, 0, 0), // slot 1 holds chunk (0,0), expected (1,0)
    )

    private fun goodRegion(): ByteArray = regionBytes(
        chunkEntry(0, 0, 0),
        chunkEntry(1, 1, 0),
    )

    @Test
    fun `a file that has just been written is copied once its time is sure to change`() {
        val world = tmp.resolve("world").also(Files::createDirectories)
        val file = world.resolve("level.dat").apply { writeText("a") }
        val written = System.currentTimeMillis()
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(java.time.Instant.ofEpochMilli(written).plusNanos(1_000)))
        var copied = 0L
        StagingMirror.afterCopyHook = { _, _ -> copied = System.currentTimeMillis() }
        StagingMirror.mirror(world, tmp.resolve("staging"))
        assertTrue(copied - written >= 45, "copied after ${copied - written} ms")
    }

    @Test
    fun `source region rewritten during copy is recopied until stable`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        val src = world.resolve("region/r.0.0.mca")
        val first = regionBytes(chunkEntry(0, 0, 0))
        val second = goodRegion()
        Files.write(src, first)
        val finalMtime = Files.getLastModifiedTime(src).toMillis() + 5_000L

        StagingMirror.afterCopyHook = { path, attempt ->
            if (attempt == 1) {
                Files.write(path, second)
                Files.setLastModifiedTime(path, FileTime.fromMillis(finalMtime))
            }
        }
        val stats = StagingMirror.mirror(world, staging)

        assertEquals(1, stats.copied)
        assertTrue(stats.warnings.isEmpty())
        val staged = staging.resolve("region/r.0.0.mca")
        assertTrue(Files.readAllBytes(staged).contentEquals(second))
        assertEquals(finalMtime, Files.getLastModifiedTime(staged).toMillis())
    }

    @Test
    fun `source that keeps changing fails the mirror and removes the staged copy`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        val src = world.resolve("region/r.0.0.mca")
        val bytes = goodRegion()
        Files.write(src, bytes)
        val baseMtime = Files.getLastModifiedTime(src).toMillis()

        StagingMirror.afterCopyHook = { path, attempt ->
            Files.write(path, bytes)
            Files.setLastModifiedTime(path, FileTime.fromMillis(baseMtime + 1_000L * attempt))
        }

        assertFailsWith<IOException> {
            StagingMirror.mirror(world, staging)
        }
        assertTrue(Files.notExists(staging.resolve("region/r.0.0.mca")))
    }

    @Test
    fun `stable world with misplaced chunk is copied with a warning`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        val src = world.resolve("region/r.0.0.mca")
        val bytes = swappedRegion()
        Files.write(src, bytes)

        val stats = StagingMirror.mirror(world, staging)

        assertEquals(1, stats.copied)
        assertEquals(1, stats.warnings.size)
        assertTrue(stats.warnings[0].contains("slot 0"), stats.warnings[0])
        assertTrue(Files.readAllBytes(staging.resolve("region/r.0.0.mca")).contentEquals(bytes))
    }

    @Test
    fun `torn staged copy is healed when marker is missing but left alone when present`() {
        val world = tmp.resolve("world")
        val staging = tmp.resolve("staging")
        Files.createDirectories(world.resolve("region"))
        val src = world.resolve("region/r.0.0.mca")
        val good = goodRegion()
        Files.write(src, good)
        val srcSize = Files.size(src)
        val srcMtime = Files.getLastModifiedTime(src)

        StagingMirror.mirror(world, staging)
        val staged = staging.resolve("region/r.0.0.mca")
        val marker = staging.resolveSibling(staging.fileName.toString() + ".verified-b53")
        assertTrue(Files.exists(marker))

        // Corrupt the STAGED copy by hand, keeping its size and mtime equal to the source's.
        val corrupt = swappedRegion()
        assertEquals(srcSize, corrupt.size.toLong())
        Files.write(staged, corrupt)
        Files.setLastModifiedTime(staged, srcMtime)

        // The marker says verification is done, so a "same size + mtime" region file is left alone.
        val withMarker = StagingMirror.mirror(world, staging)
        assertEquals(0, withMarker.copied)
        assertEquals(1, withMarker.unchanged)
        assertTrue(Files.readAllBytes(staged).contentEquals(corrupt))

        // Without the marker, the next mirror re-verifies region files and heals the torn copy.
        Files.delete(marker)
        val afterDelete = StagingMirror.mirror(world, staging)
        assertEquals(1, afterDelete.copied)
        assertEquals(0, afterDelete.unchanged)
        assertTrue(Files.readAllBytes(staged).contentEquals(good))
        assertEquals(srcMtime.toMillis(), Files.getLastModifiedTime(staged).toMillis())
        assertTrue(Files.exists(marker))
    }
}
