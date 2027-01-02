// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.hopline.compat.writeNbtFile
import net.minecraft.SharedConstants
import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorldVersionTest {

    @TempDir
    lateinit var tmp: Path

    private fun levelDat(data: Int?, name: String?, vararg also: String): Path {
        val level = CompoundTag()
        for (key in also) level.putString(key, "")
        if (data != null) level.putInt("DataVersion", data)
        if (name != null) level.put("Version", CompoundTag().apply { putString("Name", name) })
        val file = tmp.resolve("level.dat")
        writeNbtFile(CompoundTag().apply { put("Data", level) }, file)
        return file
    }

    @Test
    fun `the version is read from the file and from its bytes`() {
        val file = levelDat(3120, "1.19.2")
        assertEquals(WorldVersion(3120, "1.19.2"), WorldVersion.of(file))
        assertEquals(WorldVersion(3120, "1.19.2"), WorldVersion.of(Files.readAllBytes(file), tmp))
        assertEquals(1, Files.list(tmp).use { it.count() }.toInt(), "no temporary file stays")
    }

    @Test
    fun `a world that does not say its version has none`() {
        assertNull(WorldVersion.of(tmp.resolve("missing.dat")))
        assertNull(WorldVersion.of(levelDat(null, null)))
        assertNull(WorldVersion.of(byteArrayOf(1, 2, 3), tmp))
    }

    @Test
    fun `worlds from before the data versions do not fit in newer ones`() {
        assertEquals("1.8.9", WorldVersion.of(levelDat(null, null, "LevelName", "BorderSize"))?.name)
        assertEquals("1.7.10", WorldVersion.of(levelDat(null, null, "LevelName"))?.name)
        val world = WorldVersion.of(levelDat(null, null, "LevelName", "BorderSize"))!!
        assertTrue(world.sameWorldsAs(WorldVersion(8, "1.8.9")))
        assertFalse(world.sameWorldsAs(WorldVersion(184, "1.9.4")))
    }

    @Test
    fun `only the same version fits, neither older nor newer`() {
        val old = WorldVersion(2975, "1.18.2")
        val new = WorldVersion(3120, "1.19.2")
        assertTrue(new.sameWorldsAs(new))
        assertFalse(old.sameWorldsAs(new))
        assertFalse(new.sameWorldsAs(old))
    }

    @Test
    fun `releases that play together count as the same`() {
        assertTrue(WorldVersion(3463, "1.20").sameWorldsAs(WorldVersion(3465, "1.20.1")))
        assertTrue(WorldVersion(3955, "1.21.1").sameWorldsAs(WorldVersion(3953, "1.21")))
        assertFalse(WorldVersion(3955, "1.21.1").sameWorldsAs(WorldVersion(3465, "1.20.1")))
    }

    @Test
    fun `the running version is known`() {
        // NeoForge's copy of the game only starts inside its loader
        //? if >=1.17
        assumeTrue(runCatching { SharedConstants.tryDetectVersion() }.isSuccess)
        assertTrue(WorldVersion.running().data > 0)
    }
}
