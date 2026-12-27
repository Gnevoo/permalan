// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import com.google.gson.JsonParseException
import dev.hopline.util.Json

/**
 * One extra cloud ("volume") that holds part of a world's packs to add its free space.
 * [provider], [appKey] and [refreshToken] have the same meaning as in a CloudAccount.
 */
data class VolumeSpec(
    val id: String,
    val provider: String,
    val appKey: String,
    val refreshToken: String,
    val label: String,
    /** Being removed: no new packs go here while its packs move to the other clouds. */
    val draining: Boolean = false,
) {
    /** Never prints the credentials (volume lists end up in logs and exception messages). */
    override fun toString(): String = "VolumeSpec(id=$id, provider=$provider, label=$label, draining=$draining, appKey=***, refreshToken=***)"
}

/**
 * `worlds/<cloudId>/volumes.json` in the world's main cloud: the extra clouds its packs are spread
 * over. Absent means the world uses its main cloud only (every world before 1.2.0).
 *
 * Anyone holding the world's invite already has full access to the main cloud, so storing the
 * volumes' credentials there exposes nothing new, and invites keep their format.
 */
data class WorldVolumes(
    val version: Int = 1,
    /** Oldest PermaLAN version that can read this world; older ones would miss packs on volumes. */
    val minMod: String = MIN_MOD,
    val volumes: List<VolumeSpec> = emptyList(),
) {
    companion object {
        const val MIN_MOD = "1.2.0"

        fun path(cloudId: String): String = "worlds/$cloudId/volumes.json"

        fun parse(bytes: ByteArray): WorldVolumes {
            val raw = try {
                Json.compact.fromJson(String(bytes, Charsets.UTF_8), WorldVolumes::class.java)
            } catch (e: JsonParseException) {
                throw IllegalArgumentException("volumes.json is not valid JSON", e)
            } ?: throw IllegalArgumentException("volumes.json is empty")
            // Gson leaves missing fields null even when Kotlin says otherwise: normalise them.
            @Suppress("SENSELESS_COMPARISON")
            val list = if (raw.volumes == null) emptyList() else raw.volumes
            for (v in list) {
                @Suppress("SENSELESS_COMPARISON")
                require(v.id != null && v.provider != null && v.appKey != null && v.refreshToken != null) {
                    "volumes.json has an incomplete volume"
                }
            }
            require(list.map { it.id }.toSet().size == list.size) { "volumes.json repeats a volume id" }
            @Suppress("SENSELESS_COMPARISON")
            return WorldVolumes(
                version = raw.version,
                minMod = if (raw.minMod == null) MIN_MOD else raw.minMod,
                volumes = list.map { if (it.label == null) it.copy(label = it.provider) else it },
            )
        }

        fun encode(volumes: WorldVolumes): ByteArray = Json.compact.toJson(volumes).toByteArray(Charsets.UTF_8)

        /** Reads the volume list; null when the world has none. */
        fun load(main: StorageBackend, cloudId: String): Versioned? = main.readSmall(path(cloudId))
    }
}
