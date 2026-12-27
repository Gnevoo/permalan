// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.cloud.CloudPlayerDataStore
import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HoplineWorldFilesTest {
    @TempDir
    lateinit var tmp: Path

    private val cloudId = "0b8f7c1e-5a54-4d6e-9a55-3f1f6e0f1c11"
    private val sha = "ab".repeat(32)
    private val png = byteArrayOf(1, 2, 3)
    private val identities =
        """{"v":1,"players":{"ana":{"name":"Ana","uuid":"11111111-1111-3111-8111-111111111111","mojang":null,"first":5,"pub":"KEY"}}}"""
    private lateinit var backend: LocalFolderBackend
    private lateinit var cloud: CloudPlayerDataStore
    private lateinit var world: Path

    @BeforeEach
    fun setUp() {
        backend = LocalFolderBackend(tmp.resolve("cloud"))
        cloud = CloudPlayerDataStore(backend, cloudId)
        world = Files.createDirectories(tmp.resolve("saves/world"))
    }

    private fun write(path: String, bytes: ByteArray) {
        val file = world.resolve(path)
        Files.createDirectories(file.parent)
        Files.write(file, bytes)
    }

    private fun text(bytes: ByteArray?) = String(bytes!!, Charsets.UTF_8)
    private fun textOf(path: String) = text(Files.readAllBytes(world.resolve(path)))

    @Test
    fun `a world shared with Hopline takes its players and skins to the cloud, without passwords`() {
        write("hopline/identities.json", identities.toByteArray())
        write("hopline/skins.json", "{}".toByteArray())
        write("hopline/skins/$sha.png", png)
        write("hopline/skins/other.txt", png)

        HoplineWorldFiles.toCloud(world, cloud)

        val copied = text(cloud.readSmall("identities.json")?.bytes)
        assertTrue("11111111-1111-3111-8111-111111111111" in copied)
        assertFalse("KEY" in copied)
        assertEquals("{}", text(cloud.readSmall("skins.json")?.bytes))
        assertEquals(listOf("skins/$sha.png"), cloud.list("skins/").map { it.path })
    }

    @Test
    fun `players the cloud already knows are never replaced`() {
        write("hopline/identities.json", identities.toByteArray())
        cloud.writeIfMatch("identities.json", "{}".toByteArray(), null)

        HoplineWorldFiles.toCloud(world, cloud)

        assertEquals("{}", text(cloud.readSmall("identities.json")?.bytes))
    }

    @Test
    fun `a world that stops being permanent keeps its players, skins, passwords and join settings`() {
        write("hopline/identities.json", "{\"old\":true}".toByteArray())
        cloud.writeIfMatch("identities.json", identities.toByteArray(), null)
        cloud.writeIfMatch("skins.json", "{}".toByteArray(), null)
        val skin = Files.write(tmp.resolve("skin.png"), png)
        cloud.upload("skins/$sha.png", skin)
        WorldSettingsStore.write(backend, cloudId, WorldSettings(onlineMode = true, passwordsEnabled = true, autoSkins = false), null)

        HoplineWorldFiles.toWorld(cloud, cloudId, world)

        assertEquals(identities, textOf("hopline/identities.json"))
        assertContentEquals(png, Files.readAllBytes(world.resolve("hopline/skins/$sha.png")))
        assertTrue(cloudId in textOf("hopline.json"))
        val back = HoplineWorldFiles.settings(world, WorldSettings(difficulty = "hard"))
        assertEquals(
            WorldSettings(difficulty = "hard", onlineMode = true, passwordsEnabled = true, autoSkins = false),
            back,
        )
    }

    @Test
    fun `nothing is created for a world that is not on this PC`() {
        cloud.writeIfMatch("identities.json", identities.toByteArray(), null)
        val missing = tmp.resolve("saves/missing")
        HoplineWorldFiles.toWorld(cloud, cloudId, missing)
        assertFalse(Files.exists(missing))
    }

    @Test
    fun `a new permanent world starts with its own rules and later ones are not touched`() {
        val rules = WorldSettings(difficulty = "HARD", defaultGameMode = "CREATIVE", pvp = false)
        assertNull(backend.readSmall(WorldSettingsStore.path(cloudId)))

        val first = WorldSettingsStore.readOrCreate(backend, cloudId) { rules }
        assertEquals("hard", first.difficulty)
        assertEquals("creative", first.defaultGameMode)
        assertEquals(first, WorldSettingsStore.read(backend, cloudId).first)

        val second = WorldSettingsStore.readOrCreate(backend, cloudId) { error("must not ask again") }
        assertEquals(first, second)
    }
}
