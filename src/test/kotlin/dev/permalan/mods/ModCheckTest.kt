// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import dev.permalan.host.ModList
import kotlin.io.path.writeText
import net.minecraft.network.chat.Component
//? if >=1.19
import net.minecraft.network.chat.contents.TranslatableContents
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModCheckTest {

    @TempDir
    lateinit var tmp: Path

    private fun translation(component: Component) =
        //? if >=1.19 {
        component.contents as TranslatableContents
        //?} else
        /*component as net.minecraft.network.chat.TranslatableComponent*/

    private fun keyOf(component: Component): String = translation(component).key

    private fun argOf(component: Component): String =
        translation(component).args.filterIsInstance<String>().first()

    @Test
    fun `platform, own mods, fabric modules and libraries are never compared`() {
        val input = listOf(
            "java@17", "minecraft@1.21.1", "fabricloader@0.16.10", "mixinextras@0.3.5",
            "neoforge@21.1.0", "forge@47.4.32", "permalan@1.3.4", "hopline@1.1.1",
            "fabric-rendering-v1@3.0.0", "fabric-api@0.100.0+1.21.1", "fabric_api@0.100.0",
            "fabric-language-kotlin@1.11.0+kotlin.2.0.0", "kotlinforforge@5.0", "architectury@13.0", "geckolib@4.7",
            "toms_storage@1.21-2.4.2",
        )
        assertEquals(listOf("toms_storage@1.21-2.4.2"), ModCheck.comparable(input))
    }

    @Test
    fun `other versions of libraries and loader say nothing, for guests or hosts`() {
        val cloud = listOf("create@6.0", "fabric-language-kotlin@1.11.0", "fabric-api@0.100", "forge@47.4.32", "permalan@1.3.3")
        val local = listOf("create@6.0", "fabric-language-kotlin@1.13.2", "fabric-api@0.116", "forge@47.3.0", "permalan@1.3.5")
        assertEquals(ModVerdict.Ok, ModCheck.forJoin(cloud, local))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(cloud, local))
    }

    @Test
    fun `a missing or extra library never blocks nor warns`() {
        val withLib = listOf("create@6.0", "architectury@13.0", "kotlinforforge@5.0")
        val without = listOf("create@6.0")
        assertEquals(ModVerdict.Ok, ModCheck.forJoin(withLib, without))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(withLib, without))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(without, withLib))
    }

    @Test
    fun `libraries with content of their own are still compared`() {
        val content = listOf("moonlight", "sophisticatedcore", "bclib", "ftblibrary", "lithostitched", "cobblecuisine", "patchouli")
        assertTrue(content.none { it in dev.permalan.PermaLan.neverComparedModIds() })
        assertIs<ModVerdict.Block>(ModCheck.forHost(listOf("cobblecuisine@1.0"), emptyList()))
    }

    @Test
    fun `installed libraries are recorded so that other versions of PermaLAN ignore them too`() {
        val before = dev.permalan.PermaLan.modListProvider
        try {
            dev.permalan.PermaLan.modListProvider = { listOf("create@6.0", "geckolib@4.7") }
            val recorded = dev.permalan.PermaLan.detectedIgnorableModIds()
            assertTrue("geckolib" in recorded)
            assertFalse("create" in recorded)
        } finally {
            dev.permalan.PermaLan.modListProvider = before
        }
    }

    @Test
    fun `an accepted difference is not asked again, a new one is`() {
        val accepted = AcceptedMods(tmp.resolve("sub").resolve("accepted-mods.json"))
        fun differences(localVersion: String, vararg extra: String): Set<String> =
            assertIs<ModVerdict.Warn>(
                ModCheck.forHost(listOf("create@6.0.0"), listOf("create@$localVersion") + extra),
            ).differences

        val first = differences("6.0.4", "toms_storage@2")
        assertFalse(accepted.covers("w", true, first))
        accepted.add("w", true, first)
        val reread = AcceptedMods(tmp.resolve("sub").resolve("accepted-mods.json"))
        assertTrue(reread.covers("w", true, first))
        assertTrue(reread.covers("w", true, differences("6.0.4")))
        assertFalse(reread.covers("w", true, differences("6.0.5")))
        assertFalse(reread.covers("w", true, differences("6.0.4", "waystones@1")))
        assertFalse(reread.covers("w", false, first), "joining and hosting are separate decisions")
        assertFalse(reread.covers("other", true, first))
        assertFalse(reread.covers("w", true, emptySet()))
    }

    @Test
    fun `an unreadable accepted-mods file asks again and is replaced`() {
        val file = tmp.resolve("accepted-mods.json")
        file.writeText("not json")
        val accepted = AcceptedMods(file)
        assertFalse(accepted.covers("w", false, setOf("a@1>2")))
        accepted.add("w", false, setOf("a@1>2"))
        assertTrue(accepted.covers("w", false, setOf("a@1>2")))
    }

    @Test
    fun `forJoin missing mod is a block`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2", "fabric-api@0.100.0"),
            local = listOf("fabric-api@0.100.0", "fabric-rendering-v1@3.0.0"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.join_block.title", keyOf(block.title))
        assertEquals("permalan.mods.join_block.missing", keyOf(block.lines[0]))
        assertTrue(argOf(block.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.join_block.hint", keyOf(block.lines[1]))
    }

    @Test
    fun `forJoin changed version is a warning`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.5.0"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals("permalan.mods.warn.changed", keyOf(warn.lines[0]))
        assertTrue(argOf(warn.lines[0]).contains("toms_storage"))
        assertTrue(argOf(warn.lines[0]).contains("1.21-2.4.2"))
        assertTrue(argOf(warn.lines[0]).contains("1.21-2.5.0"))
        assertEquals("permalan.mods.warn.changed_hint", keyOf(warn.lines[1]))
    }

    @Test
    fun `forJoin extra mods only is ok`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.4.2", "create@0.5.1"),
        )
        assertEquals(ModVerdict.Ok, verdict)
    }

    @Test
    fun `forHost extra mod is a warning`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("create@0.5.1"),
            local = listOf("create@0.5.1", "toms_storage@1.21-2.4.2"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals("permalan.mods.warn.extra", keyOf(warn.lines[0]))
        assertTrue(argOf(warn.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.warn.extra_hint", keyOf(warn.lines[1]))
    }

    @Test
    fun `forHost missing and extra is a block`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("create@0.5.1"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.host_block.title", keyOf(block.title))
        assertEquals("permalan.mods.host_block.missing", keyOf(block.lines[0]))
        assertTrue(argOf(block.lines[0]).contains("toms_storage 1.21-2.4.2"))
        assertEquals("permalan.mods.host_block.hint", keyOf(block.lines[1]))
        assertEquals(listOf("toms_storage"), block.missingIds)
    }

    @Test
    fun `forJoin block leaves missing ids empty`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = emptyList(),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertTrue(block.missingIds.isEmpty())
    }

    @Test
    fun `removeFromCloud drops mods and nested entries`() {
        val backend = LocalFolderBackend(tmp, 10L shl 20)
        val cloudId = "world-remove"
        val path = "worlds/$cloudId/mods.json"
        val initial = ModList.toJson(listOf("a@1", "toms_storage@2"), setOf("cloth"))
        assertIs<dev.permalan.cloud.CasResult.Ok>(backend.writeIfMatch(path, initial, null))

        ModCheck.removeFromCloud(backend, cloudId, setOf("toms_storage"))

        val cur = backend.readSmall(path)!!
        assertEquals(listOf("a@1"), ModList.fromJson(cur.bytes))
        assertEquals(setOf("cloth"), ModList.nestedFromJson(cur.bytes))
    }

    @Test
    fun `removeFromCloud drops nested id and is a no-op when absent`() {
        val backend = LocalFolderBackend(tmp, 10L shl 20)
        val cloudId = "world-remove-nested"
        val path = "worlds/$cloudId/mods.json"
        val initial = ModList.toJson(listOf("a@1"), setOf("cloth", "toms_storage"))
        backend.writeIfMatch(path, initial, null)

        ModCheck.removeFromCloud(backend, cloudId, setOf("toms_storage"))
        val cur = backend.readSmall(path)!!
        assertEquals(listOf("a@1"), ModList.fromJson(cur.bytes))
        assertEquals(setOf("cloth"), ModList.nestedFromJson(cur.bytes))

        ModCheck.removeFromCloud(backend, "missing-world", setOf("a"))
    }

    @Test
    fun `forHost changed and extra is one warning with both groups`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("toms_storage@1.21-2.4.2"),
            local = listOf("toms_storage@1.21-2.5.0", "create@0.5.1"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        assertEquals("permalan.mods.warn.title", keyOf(warn.title))
        assertEquals(
            listOf(
                "permalan.mods.warn.changed",
                "permalan.mods.warn.changed_hint",
                "permalan.mods.warn.extra",
                "permalan.mods.warn.extra_hint",
                "permalan.mods.ignore_hint",
            ),
            warn.lines.map(::keyOf),
        )
        assertTrue(argOf(warn.lines[0]).contains("toms_storage"))
        assertTrue(argOf(warn.lines[2]).contains("create 0.5.1"))
    }

    @Test
    fun `forJoin missing beats changed`() {
        val verdict = ModCheck.forJoin(
            cloud = listOf("toms_storage@1.21-2.4.2", "create@0.5.1"),
            local = listOf("create@0.5.2"),
        )
        val block = assertIs<ModVerdict.Block>(verdict)
        assertEquals("permalan.mods.join_block.title", keyOf(block.title))
        assertEquals(2, block.lines.size)
    }

    @Test
    fun `forHost ignores hidden nested mods`() {
        val verdict = ModCheck.forHost(
            cloud = listOf("create@0.5.1"),
            local = listOf("create@0.5.1", "toms_storage@2", "cloth-config@15"),
            hidden = setOf("cloth-config"),
        )
        val warn = assertIs<ModVerdict.Warn>(verdict)
        val text = warn.lines
            .flatMap { translation(it).args.filterIsInstance<String>() }
            .joinToString("\n")
        assertTrue(text.contains("toms_storage"))
        assertFalse(text.contains("cloth-config"))
    }

    @Test
    fun `missing cloud mods json is ok for join and host`() {
        val local = listOf("toms_storage@1.21-2.4.2")
        assertEquals(ModVerdict.Ok, ModCheck.forJoin(null, local))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(null, local))
    }

    @Test
    fun `a mod list that cannot be read is not taken for a world without one`() {
        val cloud = LocalFolderBackend(tmp, 10L shl 20)
        assertNull(ModCheck.readCloud(cloud, "w"))

        val offline = object : StorageBackend by cloud {
            override fun readSmall(path: String): Versioned? = throw IOException("offline")
        }
        assertFailsWith<IOException> { ModCheck.readCloud(offline, "w") }
        ModCheck.prefetch(offline, "w")
        assertFailsWith<IOException> { ModCheck.readCloud(offline, "w") }

        // Only that attempt fails: the next one reads again.
        cloud.writeIfMatch("worlds/w/mods.json", ModList.toJson(listOf("toms_storage@1")), null)
        assertEquals(listOf("toms_storage@1"), ModCheck.readCloud(cloud, "w")?.mods)
    }

    @Test
    fun `client-only mods never warn on join, missing or extra (B56)`() {
        val clientOnly = setOf("xaerominimap", "voxelmap", "iris")
        val cloud = listOf("create@6.0", "xaerominimap@25.0", "voxelmap@1.0")
        val local = listOf("create@6.0", "iris@1.8")
        assertIs<ModVerdict.Ok>(ModCheck.forJoin(cloud, local, clientOnly))
        assertIs<ModVerdict.Ok>(ModCheck.forHost(cloud, local, clientOnly))
    }

    @Test
    fun `content mods still warn when client-only ones are hidden (B56)`() {
        val clientOnly = setOf("xaerominimap")
        val verdict = ModCheck.forJoin(listOf("create@6.0", "xaerominimap@25.0"), listOf("xaerominimap@25.0"), clientOnly)
        assertFalse(verdict is ModVerdict.Ok)
    }

    @Test
    fun `the built-in client-only list covers common minimaps (B56)`() {
        val ids = dev.permalan.PermaLan.clientOnlyModIds()
        assertTrue(listOf("xaerominimap", "xaeroworldmap", "journeymap", "voxelmap", "sodium", "iris", "modmenu", "xaerolib", "mousetweaks").all { it in ids })
    }

    @Test
    fun `mods ignored in the world settings are read from the cloud, and nothing is ignored without them`() {
        val backend = LocalFolderBackend(tmp, 10L shl 20)
        assertEquals(emptySet(), ModCheck.ignoredByWorld(backend, "w"))
        val settings = dev.permalan.world.WorldSettings(ignoredMods = listOf(" waystones ", "bad id!", "waystones", "create"))
        dev.permalan.world.WorldSettingsStore.write(backend, "w", settings, null)
        assertEquals(setOf("create", "waystones"), ModCheck.ignoredByWorld(backend, "w"))
        // An ignored content mod neither blocks nor warns, whether it is missing, extra or another version.
        val ignored = setOf("waystones")
        assertEquals(ModVerdict.Ok, ModCheck.forJoin(listOf("waystones@1"), emptyList(), ignored))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(listOf("waystones@1"), emptyList(), ignored))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(emptyList(), listOf("waystones@1"), ignored))
        assertEquals(ModVerdict.Ok, ModCheck.forHost(listOf("waystones@1"), listOf("waystones@2"), ignored))
    }
}
