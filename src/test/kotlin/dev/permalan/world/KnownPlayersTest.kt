package dev.permalan.world

import com.mojang.authlib.GameProfile
import dev.hopline.players.IdentityRegistry
import dev.hopline.players.PlayerDataStore
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KnownPlayersTest {

    @TempDir
    lateinit var tmp: Path

    private val mojang = UUID.fromString("22222222-2222-4222-8222-222222222222")
    private val other = UUID.fromString("44444444-4444-4444-8444-444444444444")

    private class MemoryStore : PlayerDataStore {
        private val files = HashMap<String, ByteArray>()
        override fun readSmall(path: String) = files[path]?.let { PlayerDataStore.Versioned(it, "e") }
        override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): PlayerDataStore.Write {
            files[path] = bytes
            return PlayerDataStore.Write.Ok("e")
        }
        override fun upload(path: String, file: Path) = throw UnsupportedOperationException()
        override fun readRange(path: String, offset: Long, length: Int) = throw UnsupportedOperationException()
        override fun list(prefix: String): List<PlayerDataStore.Entry> = emptyList()
    }

    private fun registry() = IdentityRegistry(MemoryStore(), autoSave = false).also { assertTrue(it.load()) }

    private fun offline(name: String) = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray())

    private fun save(id: UUID, at: Long) {
        val file = Files.createDirectories(tmp.resolve("playerdata")).resolve("$id.dat")
        Files.write(file, byteArrayOf(1))
        Files.setLastModifiedTime(file, FileTime.fromMillis(at))
    }

    private fun cache(vararg players: Pair<UUID, String>) {
        Files.write(
            tmp.resolve("usercache.json"),
            players.joinToString(",", "[", "]") { """{"name":"${it.second}","uuid":"${it.first}","expiresOn":"2020-01-01 00:00:00 +0000"}""" }
                .toByteArray(),
        )
    }

    private fun import(registry: IdentityRegistry, lookup: (UUID) -> String? = { null }) =
        KnownPlayers.import(tmp.resolve("playerdata"), tmp.resolve("usercache.json"), registry, lookup)

    private fun joinOffline(registry: IdentityRegistry, name: String) =
        registry.resolve(GameProfile(offline(name), name), false).id

    @Test
    fun `a friend from before keeps their data when joining in offline mode`() {
        save(mojang, 1_000_000)
        cache(mojang to "Friend")
        val registry = registry()
        import(registry)
        assertEquals(mojang, joinOffline(registry, "Friend"))
        assertEquals(offline("Stranger"), joinOffline(registry, "Stranger"))
    }

    @Test
    fun `a name missing from the user cache is looked up`() {
        save(mojang, 1_000_000)
        val registry = registry()
        import(registry) { if (it == mojang) "Friend" else null }
        assertEquals(mojang, joinOffline(registry, "Friend"))
    }

    @Test
    fun `a failed lookup keeps the players already recorded`() {
        save(mojang, 1_000_000)
        save(other, 2_000_000)
        cache(mojang to "Friend")
        val registry = registry()
        import(registry) { throw IOException("offline") }
        assertEquals(setOf("friend"), registry.snapshot().players.keys)
    }

    @Test
    fun `a player already recorded keeps their UUID`() {
        save(mojang, 1_000_000)
        cache(mojang to "Friend")
        val registry = registry()
        joinOffline(registry, "Friend")
        import(registry)
        assertEquals(offline("Friend"), joinOffline(registry, "Friend"))
    }

    @Test
    fun `newer offline progress is kept`() {
        save(mojang, 1_000_000)
        save(offline("Friend"), 2_000_000)
        cache(mojang to "Friend")
        val registry = registry()
        import(registry)
        assertEquals(offline("Friend"), joinOffline(registry, "Friend"))
    }

    @Test
    fun `the last account to play with a name keeps it`() {
        save(mojang, 1_000_000)
        save(other, 2_000_000)
        cache(mojang to "Friend", other to "Friend")
        val registry = registry()
        import(registry)
        assertEquals(other, joinOffline(registry, "Friend"))
    }

    @Test
    fun `a world without player data does nothing`() {
        val registry = registry()
        import(registry) { error("not expected") }
        assertTrue(registry.snapshot().players.isEmpty())
    }
}
