// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

class WorldTracesTest {
    @TempDir
    lateinit var dir: Path

    private val cloudId = "12ab34cd-0000-4000-8000-000000000001"
    private val traces = WorldTraces(cloudId, "My world", setOf("Own folder"))

    private fun file(path: String, at: Long): Path {
        val f = dir.resolve(path)
        Files.createDirectories(f.parent)
        Files.writeString(f, "x")
        Files.setLastModifiedTime(f, FileTime.fromMillis(at))
        return f
    }

    private fun names(all: List<Path>) = all.map { dir.relativize(it).toString().replace('\\', '/') }.sorted()

    @Test
    fun `finds what JEI has kept as a guest and as the host`() {
        for (f in listOf(
            "local/PermaLAN-My world-12ab34cd", "local/PermaLAN-My world-12ab34cd-2", "local/Own folder", "local/Another", "local/PermaLAN-My world-99999999",
            "server/My world (permalan-12ab34cd)", "server/My world (127.0.0.1 54914)", "server/My world (play.example.com)", "server/Another (127.0.0.1 54914)",
        )) file("$f/bookmarks.ini", 1000)
        assertEquals(
            listOf(
                "local/Own folder", "local/PermaLAN-My world-12ab34cd", "local/PermaLAN-My world-12ab34cd-2",
                "server/My world (127.0.0.1 54914)", "server/My world (permalan-12ab34cd)",
            ),
            names(traces.ofJei(dir)),
        )
    }

    @Test
    fun `finds what JourneyMap has kept, by its own number if there is one`() {
        for (f in listOf("sp/PermaLAN-My world-12ab34cd", "sp/PermaLAN-My world-12ab34cd-2_n~1", "sp/Another_n~2", "mp/My~world", "mp/My~world_n~1", "mp/Another")) {
            file("$f/waypoints/a.json", 1000)
        }
        assertEquals(listOf("mp/My~world", "sp/PermaLAN-My world-12ab34cd"), names(traces.ofJourneyMap(dir, null)))
        assertEquals(
            listOf("mp/My~world_n~1", "sp/PermaLAN-My world-12ab34cd", "sp/PermaLAN-My world-12ab34cd-2_n~1"), names(traces.ofJourneyMap(dir, "n-1")),
        )
    }

    @Test
    fun `finds the number JourneyMap has given a world`() {
        assertNull(WorldTraces.journeyMapNumber(dir))
        val number = "55034919-2877-4e9e-9c32-cdf44ad11bca"
        val f = file("data/WorldUUID.dat", 1000)
        Files.newOutputStream(f).use { o -> java.util.zip.GZIPOutputStream(o).use { it.write("\u0008world_uuid\u0000$".toByteArray() + number.toByteArray() + byteArrayOf(0)) } }
        assertEquals(number, WorldTraces.journeyMapNumber(dir))
    }

    @Test
    fun `goes on with the plans that were changed last`() {
        file("litematica/litematica_permalan-12ab34cd_dim_minecraft_overworld.json", 1000)
        file("litematica/litematica_PermaLAN-My world-12ab34cd_dim_minecraft_overworld.json", 3000)
        file("minihud/permalan-12ab34cd.json", 2000)
        file("minihud/not PermaLAN-My world-12ab34cd.json", 9000)
        file("other/other_permalan-12ab34cd.json", 9000)
        val names = listOf("permalan-12ab34cd", "PermaLAN-My world-12ab34cd")
        assertEquals("PermaLAN-My world-12ab34cd", traces.newestName(dir, names))
        file("minihud/permalan-12ab34cd.json", 4000)
        assertEquals("permalan-12ab34cd", traces.newestName(dir, names))
        assertNull(traces.newestName(dir, listOf("nobody")))
    }

    @Test
    fun `an empty or missing folder is not where the player was`() {
        val old = file("a/deep/er/x", 1000).parent.parent.parent
        val new = file("b/y", 2000).parent
        val empty = Files.createDirectories(dir.resolve("c"))
        val none = dir.resolve("none")
        assertEquals(new, WorldTraces.newest(listOf(empty, old, new), none))
        assertEquals(new, WorldTraces.newest(listOf(empty, old), new))
        assertEquals(none, WorldTraces.newest(listOf(empty), none))
        assertEquals(none, WorldTraces.newest(emptyList(), none))
        // Not the parts of a path that is given, which are there as well.
        val relative = Path.of("src", "main")
        assertEquals(relative.resolve("nothing"), WorldTraces.newest(emptyList(), relative.resolve("nothing")))
    }
}
