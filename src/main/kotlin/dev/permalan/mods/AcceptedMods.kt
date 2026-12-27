// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * The mod differences the player already said "continue anyway" to, per world, so the same warning is not shown
 * on every join. A new difference (another mod or another version) asks again. Hosting and joining are kept apart:
 * accepting a version to visit a world is not accepting it to save the world.
 */
class AcceptedMods(private val file: Path) {
    fun covers(cloudId: String, forHost: Boolean, differences: Set<String>): Boolean =
        differences.isNotEmpty() && read()[key(cloudId, forHost)].orEmpty().containsAll(differences)

    fun add(cloudId: String, forHost: Boolean, differences: Set<String>) {
        if (differences.isEmpty()) return
        try {
            val all = LinkedHashMap(read())
            val key = key(cloudId, forHost)
            val merged = LinkedHashSet(all[key].orEmpty())
            // Re-added at the end, so the cap drops the differences not seen for longest.
            merged.removeAll(differences)
            merged.addAll(differences)
            all[key] = merged.toList().takeLast(MAX_PER_WORLD)
            Files.createDirectories(file.parent)
            AtomicFiles.writeAtomic(file, gson.toJson(all))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not remember the accepted mod differences: {}", e.toString())
        }
    }

    private fun key(cloudId: String, forHost: Boolean) = if (forHost) "$cloudId/host" else "$cloudId/join"

    private fun read(): Map<String, List<String>> = try {
        if (!Files.exists(file)) emptyMap() else gson.fromJson(file.readText(), TYPE) ?: emptyMap()
    } catch (e: Exception) {
        PermaLan.LOG.warn("Ignoring the unreadable {}: {}", file.fileName, e.toString())
        emptyMap()
    }

    private companion object {
        const val MAX_PER_WORLD = 1000
        val gson = Gson()
        val TYPE: java.lang.reflect.Type = object : TypeToken<Map<String, List<String>>>() {}.type
    }
}
