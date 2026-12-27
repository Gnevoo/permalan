// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import com.google.gson.Gson
import dev.permalan.backup.BackupKind
import dev.permalan.backup.BackupStore
import dev.permalan.config.PermaLanStore
import dev.permalan.invite.InviteCodec
import dev.permalan.world.WorldSettingsStore
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.nio.file.Paths
import org.junit.jupiter.api.io.TempDir

/**
 * Regression guard for the 1.2.x -> 1.3.0 upgrade: the files `src/test/resources/upgrade-1.2/` are
 * written exactly in the 1.2.x on-disk formats (fake values everywhere), and this test loads them
 * with the 1.3.0 readers, asserting every field survives. A change in 1.3.0 that stops reading a
 * 1.2.x field makes one of these tests fail.
 */
class UpgradeFrom12Test {

    @field:TempDir
    lateinit var gameDir: Path

    private val dropboxId = "22222222-2222-2222-2222-222222222222"
    private val cloudId = "44444444-4444-4444-4444-444444444444"
    private val guestCloudId = "55555555-5555-5555-5555-555555555555"

    /** Copies the whole 1.2.x fixture tree into [gameDir], preserving the relative layout. */
    private fun copyFixtures(): Path {
        val url = javaClass.classLoader.getResource("upgrade-1.2")
        assertNotNull(url, "upgrade-1.2 fixture directory missing from test resources")
        val source = Paths.get(url.toURI())
        Files.walk(source).use { stream ->
            for (src in stream) {
                val dest = gameDir.resolve(source.relativize(src).toString())
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dest)
                } else {
                    dest.parent?.let { Files.createDirectories(it) }
                    Files.copy(src, dest)
                }
            }
        }
        return gameDir
    }

    @Test
    fun `accounts, bindings and guest worlds from 1-2-x load with all fields`() {
        copyFixtures()
        val store = PermaLanStore(gameDir.resolve("config").resolve("permalan"))

        val accounts = store.accounts()
        assertEquals(3, accounts.size)

        val gscript = accounts.first { it.provider == "gscript" }
        assertEquals("11111111-1111-1111-1111-111111111111", gscript.id)
        assertEquals("https://script.google.com/macros/s/FAKE_SCRIPT_ID/exec", gscript.appKey)
        assertEquals("Test Google", gscript.label)
        assertEquals("test-refresh-token", gscript.refreshToken)
        assertEquals(1735689600000L, gscript.createdAt)

        val dropbox = accounts.first { it.provider == "dropbox" }
        assertEquals(dropboxId, dropbox.id)
        assertEquals("test-dropbox-app-key", dropbox.appKey)
        assertEquals("Test Dropbox", dropbox.label)
        assertEquals("test-refresh-token", dropbox.refreshToken)
        assertTrue(dropbox.refreshToken.isNotBlank())

        val s3 = accounts.first { it.provider == "s3" }
        assertEquals("33333333-3333-3333-3333-333333333333", s3.id)
        assertEquals("s3v1|https://test.example.com|auto|test-bucket|permalan/", s3.appKey)
        assertEquals("test-access-key:test-secret-key", s3.refreshToken)

        // world binding file: <safe>-<hash>.json naming still resolves, levelId -> cloudId intact
        val binding = store.binding("Mundo_permanente")
        assertNotNull(binding)
        assertEquals("Mundo_permanente", binding.levelId)
        assertEquals(dropboxId, binding.accountId)
        assertEquals(cloudId, binding.cloudId)
        assertEquals(1735689600000L, binding.enabledAt)
        assertEquals(binding, store.bindingForCloud(cloudId))
        assertEquals(dropboxId, store.accountForCloud(cloudId))
        assertNotNull(store.account(binding.accountId))

        // guest-worlds.json: cloudId -> accountId remembered from the invite join
        assertEquals("11111111-1111-1111-1111-111111111111", store.accountForCloud(guestCloudId))
    }

    @Test
    fun `backups-json from 1-2-x loads with entries and retention`() {
        copyFixtures()
        val store = BackupStore(gameDir.resolve("permalan").resolve("backups")) { 1_800_000_000_000L }

        assertEquals(30, store.retentionDays)
        val entries = store.list()
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("Mundo_permanente-anterior-20250707-120000", entry.name)
        assertEquals(BackupKind.REPLACED, entry.kind)
        assertTrue(entry.isDirectory)
        assertEquals("Mundo permanente", entry.worldName)
        assertEquals(1751884800000L, entry.createdAtMillis)
        assertEquals(123456L, entry.sizeBytes)
        assertTrue(entry.kept)
        assertTrue(Files.exists(entry.path.resolve("level.dat")))
    }

    @Test
    fun `cached world settings from 1-2-x load with every flag`() {
        copyFixtures()
        val settings = WorldSettingsStore.readCache(gameDir, cloudId)

        assertEquals(1, settings.version)
        assertTrue(settings.onlineMode)
        assertTrue(settings.whitelistEnabled)
        assertEquals(listOf("Host_uno"), settings.whitelist)
        assertEquals("hard", settings.difficulty)
        assertEquals("creative", settings.defaultGameMode)
        assertFalse(settings.pvp)
        assertTrue(settings.commandsForPlayers)
        assertEquals(listOf("Host_uno"), settings.priorityHosts)
        assertEquals(10, settings.uploadIntervalMinutes)
        assertTrue(settings.passwordsEnabled)
        assertFalse(settings.skinsEnabled)
        assertFalse(settings.autoSkins)
        assertFalse(settings.customSkinCommands)
        assertEquals("Test MOTD", settings.motdLine1)
        assertEquals("Segunda linea", settings.motdLine2)
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", settings.iconHash)
    }

    @Test
    fun `client settings from 1-2-x parse with the reader's own model`() {
        // ClientSettings has no path-injectable constructor (it reads
        // Minecraft.getInstance().gameDirectory), so this checks the file format against the
        // reader's private parse model, which is byte-identical to the 1.2.x one.
        copyFixtures()
        val json = gameDir.resolve("config").resolve("permalan-client.json").readText()
        val model = Class.forName("dev.permalan.client.ClientSettingsData")
        val parsed = Gson().fromJson(json, model)
        assertEquals(true, model.getDeclaredField("debugMode").apply { isAccessible = true }.get(parsed))
    }

    @Test
    fun `a permalan1 invite built in the 1-2-x format still decodes`() {
        // 1.2.x InviteCodec.encode: compact Gson of the Invite in declaration field order
        // (provider, appKey, refreshToken, cloudId, name), Base64 URL alphabet without padding.
        val payload =
            "{\"provider\":\"dropbox\",\"appKey\":\"test-dropbox-app-key\"," +
                "\"refreshToken\":\"test-refresh-token\",\"cloudId\":\"$cloudId\"," +
                "\"name\":\"Mundo permanente\"}"
        val inviteText = "permalan1:" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))

        val invite = InviteCodec.decode(inviteText)
        assertNotNull(invite)
        assertEquals("dropbox", invite.provider)
        assertEquals("test-dropbox-app-key", invite.appKey)
        assertEquals("test-refresh-token", invite.refreshToken)
        assertEquals(cloudId, invite.cloudId)
        assertEquals("Mundo permanente", invite.name)
    }
}
