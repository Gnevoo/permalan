// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import com.google.gson.JsonObject
import dev.hopline.players.PlayerDataStore
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import dev.permalan.util.parseJson
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

/**
 * Who the players of a world are, their skins and how they join: Hopline keeps it in `<world>/hopline/`, a
 * permanent world in its cloud, with the same file names. These copies take it along when a world changes
 * from one to the other; without them somebody could come back as a new player, without their things.
 */
object HoplineWorldFiles {
    private const val FOLDER = "hopline"
    private const val IDENTITIES = "identities.json"
    private const val SKINS = "skins.json"
    private const val SKIN_FOLDER = "skins/"
    private const val SETTINGS = "settings.json"
    private const val MAX_SKIN_BYTES = 1L shl 20
    private val SKIN_FILE = Regex("^[0-9a-fA-F]{64}\\.png$")

    /** Copies the players of the world in [worldDir] to its [cloud], unless the cloud already knows its players. */
    fun toCloud(worldDir: Path, cloud: PlayerDataStore) {
        val folder = worldDir.resolve(FOLDER)
        val identities = folder.resolve(IDENTITIES)
        if (!Files.isRegularFile(identities) || cloud.readSmall(IDENTITIES) != null) return
        val index = folder.resolve(SKINS)
        if (Files.isRegularFile(index)) {
            for (png in skinFiles(folder)) cloud.upload(SKIN_FOLDER + png.fileName, png)
            cloud.writeIfMatch(SKINS, Files.readAllBytes(index), null)
        }
        // Last, because it is what says that the copy was made.
        cloud.writeIfMatch(IDENTITIES, withoutPasswords(Files.readAllBytes(identities)), null)
        PermaLan.LOG.info("The players Hopline knew in this world are now in its cloud")
    }

    /**
     * Copies the players and join settings of world [cloudId] from its [cloud] to [worldDir], over what an
     * earlier time with Hopline left there. The world keeps its id as Hopline's room, so the passwords,
     * which are tied to it, still work.
     */
    fun toWorld(cloud: PlayerDataStore, cloudId: String, worldDir: Path) {
        if (!Files.isDirectory(worldDir)) return
        val identities = cloud.readSmall(IDENTITIES) ?: return
        val folder = worldDir.resolve(FOLDER)
        val index = cloud.readSmall(SKINS)
        if (index != null) {
            for (skin in cloud.list(SKIN_FOLDER)) {
                val name = skin.path.removePrefix(SKIN_FOLDER)
                if (!SKIN_FILE.matches(name) || skin.size > MAX_SKIN_BYTES) continue
                AtomicFiles.writeAtomic(folder.resolve("skins").resolve(name), cloud.readRange(skin.path, 0, skin.size.toInt()))
            }
            AtomicFiles.writeAtomic(folder.resolve(SKINS), index.bytes)
        }
        cloud.readSmall(SETTINGS)?.let {
            AtomicFiles.writeAtomic(folder.resolve(SETTINGS), joinPolicy(WorldSettingsStore.fromJson(it.bytes)))
        }
        AtomicFiles.writeAtomic(worldDir.resolve("hopline.json"), JsonObject().apply { addProperty("room", cloudId) }.toString())
        AtomicFiles.writeAtomic(folder.resolve(IDENTITIES), identities.bytes)
    }

    /** [base] with the choices made in Hopline for the world in [worldDir], if it was shared there. */
    fun settings(worldDir: Path, base: WorldSettings): WorldSettings {
        val file = worldDir.resolve(FOLDER).resolve(SETTINGS)
        if (!Files.isRegularFile(file)) return base
        return try {
            val shared = WorldSettingsStore.fromJson(Files.readAllBytes(file))
            base.copy(
                onlineMode = shared.onlineMode,
                passwordsEnabled = shared.passwordsEnabled,
                skinsEnabled = shared.skinsEnabled,
                autoSkins = shared.autoSkins,
                customSkinCommands = shared.customSkinCommands,
            )
        } catch (e: Exception) {
            PermaLan.LOG.warn("Unreadable Hopline settings in the world: {}", e.toString())
            base
        }
    }

    private fun joinPolicy(s: WorldSettings): String = JsonObject().apply {
        addProperty("onlineMode", s.onlineMode)
        addProperty("passwordsEnabled", s.passwordsEnabled)
        addProperty("skinsEnabled", s.skinsEnabled)
        addProperty("autoSkins", s.autoSkins)
        addProperty("customSkinCommands", s.customSkinCommands)
    }.toString()

    private fun skinFiles(folder: Path): List<Path> {
        val skins = folder.resolve("skins")
        if (!Files.isDirectory(skins)) return emptyList()
        return Files.list(skins).use { files ->
            files.filter { SKIN_FILE.matches(it.fileName.toString()) && Files.size(it) <= MAX_SKIN_BYTES }.collect(Collectors.toList())
        }
    }

    /** A password only works with the id of the world it was set in, and the permanent world has a new one. */
    private fun withoutPasswords(identities: ByteArray): ByteArray {
        val root = parseJson(String(identities, Charsets.UTF_8)).asJsonObject
        root.get("players")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (_, player) ->
            if (player.isJsonObject) player.asJsonObject.remove("pub")
        }
        return root.toString().toByteArray(Charsets.UTF_8)
    }
}
