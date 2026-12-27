// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModContentTest {
    @TempDir
    lateinit var tmp: Path

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun jar(name: String, vararg entries: Pair<String, ByteArray>): List<Path> =
        listOf(Files.write(tmp.resolve(name), zip(*entries)))

    private val x = ByteArray(1)

    @Test
    fun `blocks, items and terrain count as touching the world`() {
        assertTrue(ModContent.hasFiles(jar("a.jar", "assets/a/blockstates/ore.json" to x)))
        assertTrue(ModContent.hasFiles(jar("b.jar", "assets/b/models/item/gem.json" to x)))
        assertTrue(ModContent.hasFiles(jar("c.jar", "assets/c/items/gem.json" to x)))
        assertTrue(ModContent.hasFiles(jar("d.jar", "data/minecraft/worldgen/biome/plains.json" to x)))
        assertTrue(ModContent.hasFiles(jar("e.jar", "data/e/structure/house.nbt" to x)))
    }

    @Test
    fun `a library, a minimap or a restyled vanilla item do not`() {
        val harmless = jar(
            "f.jar", "f/Main.class" to x, "assets/f/lang/en_us.json" to x, "assets/f/textures/gui/map.png" to x,
            "assets/minecraft/models/item/bow.json" to x, "data/f/tags/item/x.json" to x,
        )
        assertFalse(ModContent.hasFiles(harmless))
    }

    @Test
    fun `mods bundled inside are looked into, at any level`() {
        val deep = zip("META-INF/jars/in.jar" to zip("assets/in/blockstates/x.json" to x))
        assertTrue(ModContent.hasFiles(jar("wrap.jar", "META-INF/jarjar/mid.jar" to deep)))
        assertFalse(ModContent.hasFiles(jar("wrap2.jar", "META-INF/jarjar/mid.jar" to zip("a/B.class" to x))))
    }

    @Test
    fun `folders work like jars, and what cannot be read is treated as touching the world`() {
        val clean = Files.createDirectories(tmp.resolve("clean/assets/x/lang")).parent.parent.parent
        assertFalse(ModContent.hasFiles(listOf(clean)))
        Files.createDirectories(tmp.resolve("full/assets/x/blockstates"))
        assertTrue(ModContent.hasFiles(listOf(clean, tmp.resolve("full"))))
        assertTrue(ModContent.hasFiles(emptyList()))
        assertTrue(ModContent.hasFiles(listOf(Files.write(tmp.resolve("broken.jar"), x))))
        assertTrue(ModContent.hasFiles(listOf(tmp.resolve("missing.jar"))))
    }

    @Test
    fun `the list joins the world's and the player's mods, ignored ones first`() {
        val cloud = CloudMods(listOf("create@6", "waystones@1", "geckolib@4", "bundled@1"), setOf("bundled"), setOf("minimap"))
        val rows = IgnorableMods.build(
            cloud = cloud,
            installed = listOf("create@7", "tweaks@2", "minimap@1", "fabric-api@1"),
            ignored = setOf("tweaks", "gone"),
            neverCompared = emptySet(),
            names = mapOf("create" to "Create", "tweaks" to "Tweaks"),
            touchesWorld = { it == "create" },
        )
        assertEquals(listOf("gone", "tweaks", "create", "waystones"), rows.map { it.id })
        val byId = rows.associateBy { it.id }
        assertEquals(IgnorableMod("create", "Create", "7", installed = true, touchesWorld = true), byId["create"])
        assertFalse(byId.getValue("tweaks").touchesWorld)
        // Not installed here: nobody can tell, so it is marked too.
        assertTrue(byId.getValue("waystones").touchesWorld)
        assertFalse(byId.getValue("waystones").installed)
    }
}
