// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import com.google.gson.JsonObject
import dev.hopline.util.Json
import dev.hopline.util.str
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.util.parseJson
import java.util.UUID

/**
 * `worlds/<cloudId>/player-keys.json`: the public key of each player's PC, left there when they enter so that the
 * creator can put it in the signed permissions. Nothing in this file is trusted by itself.
 */
object PlayerKeys {
    private const val ATTEMPTS = 4
    private const val MAX_PLAYERS = 1000

    fun path(cloudId: String): String = "worlds/$cloudId/player-keys.json"

    fun read(backend: StorageBackend, cloudId: String): Map<UUID, String> = parse(backend.readSmall(path(cloudId))?.bytes)

    /** Records [key] as the one of [player]. Gives up quietly when others keep writing: the next session tries again. */
    fun publish(backend: StorageBackend, cloudId: String, player: UUID, key: String) {
        repeat(ATTEMPTS) {
            val stored = backend.readSmall(path(cloudId))
            val keys = parse(stored?.bytes)
            if (keys[player] == key || (player !in keys && keys.size >= MAX_PLAYERS)) return
            val json = JsonObject()
            for ((id, known) in keys + (player to key)) json.addProperty(id.toString(), known)
            val bytes = Json.compact.toJson(json).toByteArray(Charsets.UTF_8)
            if (backend.writeIfMatch(path(cloudId), bytes, stored?.etag) is CasResult.Ok) return
        }
    }

    private fun parse(bytes: ByteArray?): Map<UUID, String> {
        if (bytes == null) return emptyMap()
        val json = try {
            parseJson(String(bytes, Charsets.UTF_8)).asJsonObject
        } catch (_: Exception) {
            return emptyMap()
        }
        return json.entrySet().mapNotNull { (id, _) ->
            val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return@mapNotNull null
            json.str(id)?.let { uuid to it }
        }.toMap()
    }
}
