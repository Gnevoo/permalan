// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LodHomeTest {
    @TempDir
    lateinit var game: Path

    private var guestIn: String? = null
    private val home by lazy { LodHome(game, game.resolve("saves"), { if (it.startsWith("PermaLAN-")) CLOUD else null }, { guestIn }, { "PermaLAN-A" }) }
    private val own get() = game.resolve("permalan-cache").resolve(CLOUD).resolve("lod")

    private fun file(path: String, content: String): Path =
        game.resolve(path).also { Files.createDirectories(it.parent) }.also { it.writeText(content) }

    /** Not the same names on 1.12.2. */
    private fun dimension(folder: String) = LodHome.dimensionOf(game.fileSystem.getPath(folder))!!

    @Test
    fun `a guest who becomes the host goes on with the same terrain`() {
        guestIn = CLOUD
        file("Distant_Horizons_server_data/World/ABC@minecraft@@overworld/DistantHorizons.sqlite", "guest")
        val asGuest = home.distantHorizons(game.resolve("Distant_Horizons_server_data/World/ABC@minecraft@@overworld"), "minecraft:overworld")
        assertEquals(own.resolve("distant-horizons/minecraft@@overworld"), asGuest)
        guestIn = null
        assertEquals(asGuest, home.distantHorizons(game.resolve("saves/PermaLAN-World-1234/data"), "minecraft:overworld"))
        assertEquals(asGuest, home.distantHorizons(game.resolve("saves/PermaLAN-World-1234-2/data"), "minecraft:overworld"))
        assertEquals("guest", asGuest!!.resolve("DistantHorizons.sqlite").readText())
    }

    @Test
    fun `a database moves with all of its parts and never over a larger one`() {
        for (part in listOf("", "-wal", "-shm")) file("saves/PermaLAN-A/data/DistantHorizons.sqlite$part", "first$part")
        file("saves/PermaLAN-A/data/raids.dat", "the world's")
        val target = home.distantHorizons(game.resolve("saves/PermaLAN-A/data"), "minecraft:overworld")!!
        for (part in listOf("", "-wal", "-shm")) assertEquals("first$part", target.resolve("DistantHorizons.sqlite$part").readText())
        assertTrue(Files.exists(game.resolve("saves/PermaLAN-A/data/raids.dat")))

        file("saves/PermaLAN-A-2/data/DistantHorizons.sqlite", "less")
        home.distantHorizons(game.resolve("saves/PermaLAN-A-2/data"), "minecraft:overworld")
        assertEquals("first", target.resolve("DistantHorizons.sqlite").readText())
    }

    @Test
    fun `dimensions stay apart and cannot leave the folder`() {
        val overworld = home.distantHorizons(game.resolve("saves/PermaLAN-A/data"), "minecraft:overworld")
        val nether = home.distantHorizons(game.resolve("saves/PermaLAN-A/DIM-1/data"), "minecraft:the_nether")
        val odd = home.distantHorizons(game.resolve("saves/PermaLAN-A/x/data"), "mod:a/../../b")!!
        assertEquals(3, setOf(overworld, nether, odd).size)
        assertEquals(own.resolve("distant-horizons"), odd.normalize().parent)
    }

    @Test
    fun `other worlds and servers are left alone`() {
        assertNull(home.distantHorizons(game.resolve("saves/Mine/data"), "minecraft:overworld"))
        assertNull(home.voxy(game.resolve("saves/Mine/voxy")))
        assertNull(home.voxy(game.resolve(".voxy/saves/example.org")))
        // Playing alone in another world right after having been a guest
        guestIn = CLOUD
        assertNull(home.voxy(game.resolve("saves/Mine/voxy")))
    }

    @Test
    fun `Voxy goes on with what the host had`() {
        file("saves/PermaLAN-A/voxy/0a1b/storage/CURRENT", "host")
        // As the game gives it
        val target = home.voxy(game.resolve("saves/PermaLAN-A/./voxy"))
        assertEquals(own.resolve("voxy"), target)
        assertEquals("host", target!!.resolve("0a1b/storage/CURRENT").readText())
        assertTrue(Files.notExists(game.resolve("saves/PermaLAN-A/voxy")))
        guestIn = CLOUD
        assertEquals(target, home.voxy(game.resolve(".voxy/saves/192.168.1.5_25565")))
    }

    @Test
    fun `the terrain of a world that is replaced is taken out of it`() {
        file("old/data/DistantHorizons.sqlite", "overworld")
        file("old/data/DistantHorizons.sqlite-wal", "more")
        file("old/DIM-1/data/DistantHorizons.sqlite", "nether")
        file("old/dimensions/mod/deep/cave/data/DistantHorizons.sqlite", "cave")
        file("old/voxy/0a1b/storage/CURRENT", "voxy")
        file("old/level.dat", "the world's")
        LodHome.gather(game.resolve("old"), own)
        fun ofHost(folder: String, dimension: String = dimension(folder)) =
            home.distantHorizons(game.resolve("saves/PermaLAN-A/$folder"), dimension)!!.resolve("DistantHorizons.sqlite").readText()
        assertEquals("overworld", ofHost("data"))
        assertEquals("nether", ofHost("DIM-1/data"))
        //? if >=1.13
        assertEquals("cave", ofHost("dimensions/mod/deep/cave/data", "mod:deep/cave"))
        assertEquals("voxy", home.voxy(game.resolve("saves/PermaLAN-A/voxy"))!!.resolve("0a1b/storage/CURRENT").readText())
        assertTrue(Files.exists(game.resolve("old/level.dat")))
    }

    @Test
    fun `whoever hosted before goes on with it as a guest, whatever little there was`() {
        file("saves/PermaLAN-A/data/DistantHorizons.sqlite", "many hours as the host")
        file("saves/PermaLAN-A/voxy/0a1b/storage/CURRENT", "many hours as the host")
        file("Distant_Horizons_server_data/World/ABC/DistantHorizons.sqlite", "a visit")
        file("permalan-cache/$CLOUD/lod/voxy/0a1b/storage/CURRENT", "a visit")
        guestIn = CLOUD
        val database = home.distantHorizons(game.resolve("Distant_Horizons_server_data/World/ABC"), dimension("data"))!!
        assertEquals("many hours as the host", database.resolve("DistantHorizons.sqlite").readText())
        val voxy = home.voxy(game.resolve(".voxy/saves/127.0.0.1_50123"))!!
        assertEquals("many hours as the host", voxy.resolve("0a1b/storage/CURRENT").readText())
        assertTrue(Files.notExists(own.resolve("voxy-old")))
    }

    @Test
    fun `terrain from the address all tunnels share is not taken over`() {
        guestIn = CLOUD
        file(".voxy/saves/127.0.0.1_50123/0a1b/storage/CURRENT", "perhaps of another world")
        val target = home.voxy(game.resolve(".voxy/saves/127.0.0.1_50123"))!!
        assertEquals(own.resolve("voxy"), target)
        assertTrue(Files.notExists(target.resolve("0a1b")))
    }

    private companion object {
        const val CLOUD = "12345678-aaaa-bbbb-cccc-1234567890ab"
    }
}
