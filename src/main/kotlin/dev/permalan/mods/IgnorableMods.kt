// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend

/** One row of the "Ignored mods" list. [installed]: this player has it, so [touchesWorld] was really checked. */
data class IgnorableMod(
    val id: String,
    val name: String,
    val version: String,
    val installed: Boolean,
    val touchesWorld: Boolean,
)

object IgnorableMods {
    /**
     * The mods it makes sense to choose about: the world's and the player's, without the ones PermaLAN never
     * compares anyway, plus every one already ignored. The ignored ones first, then by name.
     */
    fun collect(backend: StorageBackend?, cloudId: String?, installed: List<String>, ignored: Set<String>): List<IgnorableMod> {
        val cloud = if (backend == null || cloudId == null) null else runCatching { ModCheck.readCloud(backend, cloudId) }.getOrNull()
        return build(cloud, installed, ignored, PermaLan.neverComparedModIds(), names(), ModContent::touchesWorld)
    }

    private fun names(): Map<String, String> = PermaLan.installedMods().associate { it.id to it.name }

    fun build(
        cloud: CloudMods?,
        installed: List<String>,
        ignored: Set<String>,
        neverCompared: Set<String>,
        names: Map<String, String>,
        touchesWorld: (String) -> Boolean,
    ): List<IgnorableMod> {
        val hidden = neverCompared + cloud?.nested.orEmpty() + cloud?.client.orEmpty()
        val worldVersions = versions(ModCheck.comparable(cloud?.mods.orEmpty(), hidden))
        val localVersions = versions(ModCheck.comparable(installed, hidden))
        return (worldVersions.keys + localVersions.keys + ignored).map { id ->
            val isInstalled = id in localVersions || id in names
            IgnorableMod(
                id = id,
                name = names[id]?.ifBlank { null } ?: id,
                version = localVersions[id] ?: worldVersions[id].orEmpty(),
                installed = isInstalled,
                touchesWorld = !isInstalled || touchesWorld(id),
            )
        }.sortedWith(compareBy({ it.id !in ignored }, { it.name.lowercase() }, { it.id }))
    }

    private fun versions(entries: List<String>): Map<String, String> =
        entries.associate { it.substringBefore('@') to it.substringAfter('@', "") }
}
