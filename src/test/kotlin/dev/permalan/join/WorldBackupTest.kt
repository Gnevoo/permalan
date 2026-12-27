// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorldBackupTest {

    @TempDir
    lateinit var tmp: Path

    private fun entryNames(zip: Path): Set<String> {
        val names = HashSet<String>()
        ZipInputStream(Files.newInputStream(zip)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                names.add(entry.name)
                zis.closeEntry()
            }
        }
        return names
    }

    @Test
    fun `zip contains world files except session lock and leaves no tmp`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world.resolve("region"))
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2, 3))
        Files.write(world.resolve("region/r.0.0.mca"), byteArrayOf(4, 5, 6, 7))
        Files.write(world.resolve("session.lock"), byteArrayOf(9))

        val dest = tmp.resolve("backups/out.zip")
        val size = WorldBackup.zip(world, dest)

        assertEquals(size, Files.size(dest))
        assertTrue(size > 0)
        val names = entryNames(dest)
        assertTrue("level.dat" in names)
        assertTrue("region/r.0.0.mca" in names)
        assertFalse("session.lock" in names)
        assertFalse(Files.exists(dest.resolveSibling("out.zip.tmp")))
    }

    @Test
    fun `defaultDest sanitizes world name and creates backups path`() {
        val gameDir = tmp.resolve("game")
        val dest = WorldBackup.defaultDest(gameDir, "Mundo Google/x")
        assertEquals("permalan", dest.parent.parent.fileName.toString())
        assertEquals("backups", dest.parent.fileName.toString())
        assertTrue(dest.fileName.toString().startsWith("Mundo_Google_x-"))
        assertTrue(dest.fileName.toString().endsWith(".zip"))
    }
}
