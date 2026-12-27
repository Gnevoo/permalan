// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class XaeroFilesTest {
    @TempDir
    lateinit var dir: Path

    private val maps get() = dir.resolve("world-map")
    private val points get() = dir.resolve("minimap")
    private val files get() = XaeroFiles(maps, points)
    private val shared = "Multiplayer_127.0.0.1"
    private val node = "mw$-12"

    private fun put(root: Path, path: String, vararg lines: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.write(file, lines.toList())
    }

    private fun read(root: Path, path: String) = Files.readAllLines(root.resolve(path))

    private fun waypoint(name: String, x: Int, color: Int = 1) = "waypoint:$name:N:$x:64:0:$color:false:0:gui.xaero_default:false:0:0:false"

    @Test
    fun `the number of the world`() {
        put(dir, "xaeromap.txt", "id:-12")
        assertEquals(node, XaeroFiles.node(dir.resolve("xaeromap.txt")))
        put(dir, "broken.txt", "id:")
        assertNull(XaeroFiles.node(dir.resolve("broken.txt")))
        assertNull(XaeroFiles.node(dir.resolve("nothing.txt")))
    }

    @Test
    fun `a world is known with a map or with waypoints of it`() {
        assertFalse(files.knows(shared, node))
        Files.createDirectories(maps.resolve("$shared/null/$node/cache_1"))
        assertFalse(files.knows(shared, node), "an empty map")
        put(maps, "$shared/null/$node/0_0.zip", "a")
        assertTrue(files.knows(shared, node))
        assertFalse(files.knows(shared, "mw$-1"))
        put(points, "$shared/dim%0/mw$-1_1.txt", waypoint("Home", 1))
        assertTrue(files.knows(shared, "mw$-1"))
    }

    @Test
    fun `the map of another address moves, and nothing is replaced`() {
        put(maps, "$shared/null/$node/0_0.zip", "ours")
        put(maps, "Multiplayer_192.168.1.5/null/$node/0_0.zip", "theirs")
        put(maps, "Multiplayer_192.168.1.5/null/$node/1_0.zip", "only theirs")
        put(maps, "Multiplayer_192.168.1.5/null/$node/caves/3/1_0.zip", "a cave")
        put(maps, "Multiplayer_192.168.1.5/null/$node/cache_1/0_0.xwmc", "a picture")
        put(maps, "Multiplayer_192.168.1.5/null/mw$99/0_0.zip", "another world")
        put(maps, "Multiplayer_192.168.1.5/DIM-1/$node/2_2.zip", "nether")
        put(maps, "Multiplayer_Any Address/null/$node/5_5.zip", "by choice")
        files.gather(shared, node)
        assertEquals(listOf("ours"), read(maps, "$shared/null/$node/0_0.zip"))
        assertEquals(listOf("theirs"), read(maps, "Multiplayer_192.168.1.5/null/$node/0_0.zip"))
        assertEquals(listOf("only theirs"), read(maps, "$shared/null/$node/1_0.zip"))
        assertEquals(listOf("a cave"), read(maps, "$shared/null/$node/caves/3/1_0.zip"))
        assertFalse(Files.exists(maps.resolve("$shared/null/$node/cache_1")))
        assertEquals(listOf("nether"), read(maps, "$shared/DIM-1/$node/2_2.zip"))
        assertTrue(Files.exists(maps.resolve("Multiplayer_192.168.1.5/null/mw$99/0_0.zip")))
        assertTrue(Files.exists(maps.resolve("Multiplayer_Any Address/null/$node/5_5.zip")))
    }

    @Test
    fun `the map goes on where most of it is`() {
        assertNull(files.root(shared, node))
        put(points, "Multiplayer_10.0.0.1/dim%0/${node}_1.txt", waypoint("Home", 1))
        assertEquals("Multiplayer_10.0.0.1", files.root(shared, node))
        put(maps, "Multiplayer_192.168.1.5/null/$node/0_0.zip", "a")
        put(maps, "Multiplayer_192.168.1.6/null/mw$99/0_0.zip", "another world")
        assertEquals("Multiplayer_192.168.1.5", files.root(shared, node))
        put(maps, "Multiplayer_Any Address/null/$node/0_0.zip", "a")
        assertEquals("Multiplayer_Any Address", files.root(shared, node))
        put(maps, "$shared/null/$node/0_0.zip", "a")
        assertEquals(shared, files.root(shared, node))
    }

    @Test
    fun `a map that is still open moves without its lock`() {
        put(maps, "Multiplayer_192.168.1.5/null/$node/1_0.zip", "a")
        val lock = maps.resolve("Multiplayer_192.168.1.5/null/$node/.lock")
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { open ->
            open.lock()
            files.gather(shared, node)
        }
        assertEquals(listOf("a"), read(maps, "$shared/null/$node/1_0.zip"))
        files.gather(shared, node)
        assertEquals(listOf("a"), read(maps, "$shared/null/$node/1_0.zip"))
    }

    @Test
    fun `waypoints of both roles come together once`() {
        put(points, "$shared/dim%0/${node}_1.txt", "sets:gui.xaero_default:Mines", "#", waypoint("Home", 1), waypoint("Farm", 2))
        put(points, "PermaLAN-World-abcdef12-2/dim%0/waypoints.txt", "#", waypoint("Home", 1, color = 9), waypoint("Tower", 3))
        put(points, "PermaLAN-World-abcdef12/dim%-1/waypoints.txt", waypoint("Portal", 4))
        put(points, "Another world/dim%0/waypoints.txt", waypoint("Elsewhere", 5))
        val hosted = { name: String -> "abcdef12" in name }
        files.gatherHosted(hosted, shared, node)
        val merged = listOf("sets:gui.xaero_default:Mines", "#", waypoint("Home", 1), waypoint("Farm", 2), waypoint("Tower", 3))
        assertEquals(merged, read(points, "$shared/dim%0/${node}_1.txt"))
        assertEquals(merged.dropLast(1), read(points, "$shared/dim%0/${node}_1.txt.permalan-backup"))
        assertEquals(listOf(waypoint("Portal", 4)), read(points, "$shared/dim%-1/${node}_1.txt"))

        // Deleted here since then: it does not come back.
        put(points, "$shared/dim%0/${node}_1.txt", "#", waypoint("Farm", 2))
        files.gatherHosted(hosted, shared, node)
        assertEquals(listOf("#", waypoint("Farm", 2)), read(points, "$shared/dim%0/${node}_1.txt"))

        // Set while hosting with an older version.
        put(points, "PermaLAN-World-abcdef12-2/dim%0/waypoints.txt", waypoint("New", 7))
        Files.setLastModifiedTime(points.resolve("PermaLAN-World-abcdef12-2/dim%0/waypoints.txt"), FileTime.fromMillis(1_000_000))
        files.gatherHosted(hosted, shared, node)
        assertEquals(listOf("#", waypoint("Farm", 2), waypoint("New", 7)), read(points, "$shared/dim%0/${node}_1.txt"))
    }

    @Test
    fun `without any file there is nothing to do`() {
        files.gather(shared, node)
        files.gatherHosted({ true }, shared, node)
        assertFalse(Files.exists(maps))
        assertFalse(Files.exists(points))
    }
}
