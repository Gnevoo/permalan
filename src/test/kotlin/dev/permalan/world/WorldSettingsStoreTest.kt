// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorldSettingsStoreTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-settings"

    @Test
    fun `json round trip preserves all fields`() {
        val original = WorldSettings(
            version = 1,
            onlineMode = true,
            whitelistEnabled = true,
            whitelist = listOf("Alice", "Bob_123"),
            difficulty = "hard",
            defaultGameMode = "adventure",
            pvp = false,
            commandsForPlayers = true,
            priorityHosts = listOf("Alice", "Charlie"),
            uploadIntervalMinutes = 10,
            guestCopies = false,
        )

        val bytes = WorldSettingsStore.toJson(original)
        val decoded = WorldSettingsStore.fromJson(bytes)
        assertEquals(original, decoded)
    }

    @Test
    fun `unknown fields are ignored and missing fields use defaults`() {
        val json = """
            {
              "onlineMode": true,
              "unknownFlag": true,
              "extraObject": { "a": 1, "b": [1, 2, 3] },
              "whitelist": ["  Alice  ", "bad name", "alice"]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val decoded = WorldSettingsStore.fromJson(json)
        assertEquals(
            WorldSettings(
                version = 1,
                onlineMode = true,
                whitelistEnabled = false,
                whitelist = listOf("Alice"),
                difficulty = "normal",
                defaultGameMode = "survival",
                pvp = true,
                commandsForPlayers = false,
                priorityHosts = emptyList(),
                uploadIntervalMinutes = 5,
            ),
            decoded,
        )
    }

    @Test
    fun `normalize trims, filters invalid names, dedupes case-insensitively, caps at 100, and clamps values`() {
        val overLimit = (1..120).map { "Player_$it" }
        val dirty = WorldSettings(
            version = 0,
            onlineMode = false,
            whitelistEnabled = true,
            whitelist = listOf("  Alice ", "ab", "alice", "ALICE", "bad name!", "TooLongPlayerName17", "Bob_99", "bob_99"),
            difficulty = "  HARD ",
            defaultGameMode = "unknown_mode",
            pvp = false,
            commandsForPlayers = true,
            priorityHosts = overLimit,
            uploadIntervalMinutes = 99,
        )

        val normalized = WorldSettingsStore.normalize(dirty)
        assertEquals(1, normalized.version)
        assertEquals(listOf("Alice", "Bob_99"), normalized.whitelist)
        assertEquals("hard", normalized.difficulty)
        assertEquals("survival", normalized.defaultGameMode)
        assertEquals(15, normalized.uploadIntervalMinutes)
        assertEquals(100, normalized.priorityHosts.size)
        assertEquals("Player_1", normalized.priorityHosts.first())
        assertEquals("Player_100", normalized.priorityHosts.last())

        assertEquals(
            "normal",
            WorldSettingsStore.normalize(WorldSettings(difficulty = "extreme")).difficulty,
        )
        assertEquals(
            5,
            WorldSettingsStore.normalize(WorldSettings(uploadIntervalMinutes = 1)).uploadIntervalMinutes,
        )
        assertEquals(
            10,
            WorldSettingsStore.normalize(WorldSettings(uploadIntervalMinutes = 10)).uploadIntervalMinutes,
        )
    }

    @Test
    fun `old json without appearance fields uses appearance defaults`() {
        val json = """
            {
              "onlineMode": true,
              "difficulty": "hard",
              "uploadIntervalMinutes": 10
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val decoded = WorldSettingsStore.fromJson(json)
        assertEquals("", decoded.motdLine1)
        assertEquals("", decoded.motdLine2)
        assertNull(decoded.iconHash)
        assertTrue(decoded.onlineMode)
        assertEquals("hard", decoded.difficulty)
        assertEquals(10, decoded.uploadIntervalMinutes)
    }

    @Test
    fun `appearance fields round trip and are normalized`() {
        val hash = "0123456789abcdef".repeat(4)
        val settings = WorldSettings(
            motdLine1 = "  &aHello  ",
            motdLine2 = "World",
            iconHash = hash.uppercase(),
        )
        val normalized = WorldSettingsStore.normalize(settings)
        assertEquals("&aHello", normalized.motdLine1)
        assertEquals("World", normalized.motdLine2)
        assertEquals(hash, normalized.iconHash)

        val decoded = WorldSettingsStore.fromJson(WorldSettingsStore.toJson(settings))
        assertEquals(normalized, decoded)

        val parsed = WorldSettingsStore.fromJson(
            """{"motdLine1":"&bHi","motdLine2":"Line 2","iconHash":"$hash"}""".toByteArray(Charsets.UTF_8)
        )
        assertEquals("&bHi", parsed.motdLine1)
        assertEquals("Line 2", parsed.motdLine2)
        assertEquals(hash, parsed.iconHash)
    }

    @Test
    fun `motd lines are clamped and invalid icon hashes are dropped`() {
        val normalized = WorldSettingsStore.normalize(
            WorldSettings(
                motdLine1 = "&a" + "x".repeat(80),
                motdLine2 = "line1\nline2",
                iconHash = "not-a-hash",
            )
        )
        assertEquals(ServerAppearance.MAX_MOTD_VISIBLE, ServerAppearance.visibleLength(normalized.motdLine1))
        assertTrue(normalized.motdLine1.startsWith("&a"))
        assertEquals("line1 line2", normalized.motdLine2)
        assertNull(normalized.iconHash)

        val rawHeavy = WorldSettingsStore.normalize(WorldSettings(motdLine1 = "&l".repeat(150)))
        assertTrue(rawHeavy.motdLine1.length <= 200)
        assertEquals(0, ServerAppearance.visibleLength(rawHeavy.motdLine1))
    }

    @Test
    fun `read defaults when absent and write enforces cas conflict with LocalFolderBackend`() {
        val cloudDir = tmp.resolve("cloud")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })

        // Absent -> defaults + null etag
        val (initial, initialEtag) = WorldSettingsStore.read(backend, cloudId)
        assertEquals(WorldSettings(), initial)
        assertNull(initialEtag)

        // First write with null etag succeeds and writes to worlds/<cloudId>/settings.json
        val first = initial.copy(onlineMode = true, whitelist = listOf("Alice"))
        val firstWrite = assertIs<CasResult.Ok>(WorldSettingsStore.write(backend, cloudId, first, null))
        assertNotNull(backend.readSmall("worlds/$cloudId/settings.json"))

        // Second writer with stale null etag gets Conflict
        val staleNullConflict = assertIs<CasResult.Conflict>(
            WorldSettingsStore.write(backend, cloudId, first.copy(pvp = false), null)
        )
        assertEquals(firstWrite.etag, staleNullConflict.currentEtag)

        // Update with valid etag succeeds
        val second = first.copy(difficulty = "hard", uploadIntervalMinutes = 15)
        val secondWrite = assertIs<CasResult.Ok>(
            WorldSettingsStore.write(backend, cloudId, second, firstWrite.etag)
        )
        assertTrue(secondWrite.etag != firstWrite.etag)

        // Stale first etag now conflicts
        val staleEtagConflict = assertIs<CasResult.Conflict>(
            WorldSettingsStore.write(backend, cloudId, first.copy(commandsForPlayers = true), firstWrite.etag)
        )
        assertEquals(secondWrite.etag, staleEtagConflict.currentEtag)

        // Final read returns second write
        val (finalRead, finalEtag) = WorldSettingsStore.read(backend, cloudId)
        assertEquals(second, finalRead)
        assertEquals(secondWrite.etag, finalEtag)
    }
}
