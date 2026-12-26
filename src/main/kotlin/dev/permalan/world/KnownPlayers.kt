package dev.permalan.world

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.mojang.authlib.GameProfile
import dev.hopline.players.IdentityRegistry
import dev.permalan.PermaLan
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID

/**
 * Players who already had progress in a world before it was permanent.
 *
 * Vanilla LAN and mods like Essential save them under their Mojang UUID. A permanent world lets
 * non-premium accounts in by default (offline mode), where the same person arrives with a UUID made
 * from their name: with nothing recorded in the identity registry they were taken for a new player and
 * lost their inventory, advancements and statistics. Recording their Mojang UUID first keeps them.
 */
object KnownPlayers {
    private const val LOAD_WAIT_MS = 120_000L
    private const val MAX_LOOKUPS = 50
    private val gson = Gson()

    /** Runs in the background. [userCache] is the game's usercache.json, the names this PC has seen. */
    fun importAsync(playerData: Path, userCache: Path, registry: IdentityRegistry) {
        val t = Thread({
            try {
                if (registry.awaitLoaded(LOAD_WAIT_MS)) import(playerData, userCache, registry, ::mojangName)
            } catch (e: Throwable) {
                PermaLan.LOG.warn("Could not import the world's earlier players: {}", e.toString())
            }
        }, "PermaLAN-KnownPlayers")
        t.isDaemon = true
        t.start()
    }

    /**
     * Records in [registry] every Mojang UUID that has saved data and is not there yet. Names come from
     * [userCache], and from [lookup] for the rest; the first [lookup] that throws ends the lookups.
     */
    internal fun import(playerData: Path, userCache: Path, registry: IdentityRegistry, lookup: (UUID) -> String?) {
        val saved = savedPlayers(playerData)
        val recorded = registry.snapshot().players.values.flatMap { listOfNotNull(it.uuid, it.mojang) }.toSet()
        // Newest first: if two accounts have used the same name, the last one to play keeps it.
        val pending = saved.entries
            .filter { it.key.version() == 4 && it.key !in recorded }
            .sortedByDescending { it.value }
            .map { it.key }
        if (pending.isEmpty()) return

        val names = cachedNames(userCache)
        val (named, unnamed) = pending.partition { it in names }
        for (id in named) record(registry, saved, id, names.getValue(id))
        for (id in unnamed.take(MAX_LOOKUPS)) {
            val name = try {
                lookup(id)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not look up the names of the world's earlier players: {}", e.toString())
                return
            } ?: continue
            record(registry, saved, id, name)
        }
    }

    private fun record(registry: IdentityRegistry, saved: Map<UUID, Long>, id: UUID, name: String) {
        // Played later without a premium account: that is where their latest progress is.
        val offline = saved[offlineId(name)]
        if (offline != null && offline >= saved.getValue(id)) return
        // A name already recorded keeps its UUID; the registry only notes the Mojang one.
        val canonical = registry.resolve(GameProfile(id, name), true)
        PermaLan.LOG.info("Earlier player {} recorded in the identity registry (keeps their data: {})", name, canonical.id == id)
    }

    /** UUID and last save time of every player with a data file. */
    private fun savedPlayers(dir: Path): Map<UUID, Long> {
        if (!Files.isDirectory(dir)) return emptyMap()
        val out = HashMap<UUID, Long>()
        Files.newDirectoryStream(dir, "*.dat").use { files ->
            for (file in files) {
                val id = parseId(file.fileName.toString().removeSuffix(".dat")) ?: continue
                out[id] = Files.getLastModifiedTime(file).toMillis()
            }
        }
        return out
    }

    private fun cachedNames(file: Path): Map<UUID, String> {
        if (!Files.isRegularFile(file)) return emptyMap()
        return try {
            val root = gson.fromJson(String(Files.readAllBytes(file), StandardCharsets.UTF_8), JsonArray::class.java)
            val out = HashMap<UUID, String>()
            for (element in root ?: return emptyMap()) {
                val entry = element as? JsonObject ?: continue
                val id = entry.get("uuid")?.takeIf { it.isJsonPrimitive }?.let { parseId(it.asString) } ?: continue
                val name = entry.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                if (name.isNotBlank()) out[id] = name
            }
            out
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read {}: {}", file, e.toString())
            emptyMap()
        }
    }

    private fun parseId(text: String): UUID? = try {
        UUID.fromString(text).takeIf { it.toString().equals(text, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }

    /** The UUID an offline-mode server gives a player with this name. */
    private fun offlineId(name: String): UUID =
        UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(StandardCharsets.UTF_8))

    private val http by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build() }

    /** Current name of a Mojang account; null if there is no such account. */
    private fun mojangName(id: UUID): String? {
        // Joined at runtime: some launchers rewrite every Mojang URL constant (see Hopline's SkinFetcher).
        val url = StringBuilder("https://").append("sessionserver").append('.').append("mojang.com")
            .append("/session/minecraft/profile/").append(id.toString().replace("-", "")).toString()
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        return when (response.statusCode()) {
            200 -> gson.fromJson(response.body(), JsonObject::class.java)
                ?.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
            204, 404 -> null
            else -> throw java.io.IOException("HTTP ${response.statusCode()}")
        }
    }
}
