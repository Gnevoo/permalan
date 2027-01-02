// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.host.ModChange
import dev.permalan.host.ModDiff
import dev.permalan.host.ModList
import dev.permalan.world.WorldSettingsStore
import net.minecraft.network.chat.Component
import java.io.IOException

sealed class ModVerdict {
    object Ok : ModVerdict()
    data class Warn(
        val title: Component,
        val lines: List<Component>,
        /** One key per difference, to not ask again about the ones the player already accepted. */
        val differences: Set<String> = emptySet(),
    ) : ModVerdict()
    data class Block(
        val title: Component,
        val lines: List<Component>,
        val missingIds: List<String> = emptyList(),
    ) : ModVerdict()
}

data class CloudMods(val mods: List<String>, val nested: Set<String>, val client: Set<String> = emptySet())

object ModCheck {
    /** The platform and our own mods: their versions never have to match between players. */
    private val PLATFORM_IDS = setOf(
        "java", "minecraft", "fabricloader", "quilt_loader", "forge", "neoforge", "mixinextras",
        PermaLan.MOD_ID, "hopline", "hopline_steam",
    )

    /** What is worth comparing: no platform, no Fabric API modules, no libraries, nothing in [hidden]. */
    fun comparable(list: List<String>, hidden: Set<String> = emptySet()): List<String> = list.filter { entry ->
        val id = entry.substringBefore('@')
        id !in hidden && id !in PLATFORM_IDS && id !in PermaLan.TECHNICAL_MODS &&
            !id.startsWith("fabric-") && !id.startsWith("fabric_") && !id.startsWith("quilt_")
    }

    private data class Prefetch(val at: Long, val future: java.util.concurrent.CompletableFuture<CloudMods?>)
    private val prefetched = java.util.concurrent.ConcurrentHashMap<String, Prefetch>()
    private const val PREFETCH_MAX_AGE_MS = 30_000L

    /** Starts reading mods.json in the background so the join's mod check does not wait for it. */
    fun prefetch(backend: StorageBackend, cloudId: String) {
        prefetched[cloudId] = Prefetch(
            System.currentTimeMillis(),
            java.util.concurrent.CompletableFuture.supplyAsync { readCloudNow(backend, cloudId) },
        )
    }

    /**
     * The mods the world was last hosted with, or null when it has no list yet. Throws when there may be one that cannot
     * be read now: taking that for "no list" would open the world without its mods, which deletes their blocks.
     */
    @Throws(IOException::class)
    fun readCloud(backend: StorageBackend, cloudId: String): CloudMods? {
        val pre = prefetched.remove(cloudId)
        if (pre != null && System.currentTimeMillis() - pre.at < PREFETCH_MAX_AGE_MS) {
            try {
                return pre.future.get(60, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: java.util.concurrent.ExecutionException) {
                throw e.cause as? IOException ?: IOException(e) // it was already tried several times
            } catch (_: Exception) {
                // fall through to a fresh read
            }
        }
        return readCloudNow(backend, cloudId)
    }

    private fun readCloudNow(backend: StorageBackend, cloudId: String): CloudMods? =
        try {
            backend.readSmall("worlds/$cloudId/mods.json")?.let {
                CloudMods(ModList.fromJson(it.bytes), ModList.nestedFromJson(it.bytes), ModList.clientFromJson(it.bytes))
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read mods.json: {}", e.toString())
            throw IOException("mods.json could not be read", e)
        }

    /** What the world has according to its signed list: unlike mods.json, whoever hosts cannot have changed it. */
    fun fromPublished(published: WorldMods.Published): CloudMods = CloudMods(
        mods = published.list.mods.map { "${it.id}@${it.version}" },
        // The other mods of a jar come and go with it.
        nested = published.list.mods.flatMap { it.ids.drop(1) }.toSet(),
    )

    /** The mods [local] would add to the world's [cloud] that leave something in it; what a host without permission cannot do. */
    fun addedContent(cloud: List<String>?, local: List<String>, hidden: Set<String>, touchesWorld: (String) -> Boolean): List<String> =
        if (cloud == null) emptyList() else ModList.diff(comparable(cloud, hidden), comparable(local, hidden)).extra.filter(touchesWorld)

    fun notAllowed(ids: List<String>): ModVerdict.Block = ModVerdict.Block(
        Component.translatable("permalan.mods.not_allowed.title"),
        listOf(
            Component.translatable("permalan.mods.not_allowed.extra", ids.joinToString(", ")),
            Component.translatable("permalan.mods.not_allowed.hint"),
        ),
    )

    /** The mods this world's settings say not to compare. Unreadable settings ignore nothing. */
    fun ignoredByWorld(backend: StorageBackend, cloudId: String): Set<String> = try {
        WorldSettingsStore.read(backend, cloudId).first.ignoredMods.toSet()
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not read the world's ignored mods: {}", e.toString())
        emptySet()
    }

    fun removeFromCloud(backend: StorageBackend, cloudId: String, ids: Set<String>) {
        val path = "worlds/$cloudId/mods.json"
        repeat(3) {
            val cur = backend.readSmall(path) ?: return
            val mods = ModList.fromJson(cur.bytes).filter { it.substringBefore('@') !in ids }
            val nested = ModList.nestedFromJson(cur.bytes) - ids
            val client = ModList.clientFromJson(cur.bytes)
            val result = backend.writeIfMatch(path, ModList.toJson(mods, nested, client), cur.etag)
            if (result !is CasResult.Conflict) return
        }
        throw IOException("mods.json changed concurrently")
    }

    fun forJoin(cloud: List<String>?, local: List<String>, hidden: Set<String> = emptySet()): ModVerdict {
        if (cloud == null) return ModVerdict.Ok
        val cloudNorm = comparable(cloud, hidden)
        val localNorm = comparable(local, hidden)
        val diff = ModList.diff(cloudNorm, localNorm)
        if (diff.missing.isNotEmpty()) {
            val cloudMap = parse(cloudNorm)
            val joined = missingEntries(cloudMap, diff.missing).joinToString(", ")
            return ModVerdict.Block(
                Component.translatable("permalan.mods.join_block.title"),
                listOf(
                    Component.translatable("permalan.mods.join_block.missing", joined),
                    Component.translatable("permalan.mods.join_block.hint"),
                ),
            )
        }
        if (diff.changed.isNotEmpty()) {
            val joined = changedEntries(diff.changed).joinToString(", ")
            return ModVerdict.Warn(
                Component.translatable("permalan.mods.warn.title"),
                listOf(
                    Component.translatable("permalan.mods.warn.changed", joined),
                    Component.translatable("permalan.mods.warn.changed_hint"),
                ),
                differences = differenceKeys(diff),
            )
        }
        return ModVerdict.Ok
    }

    fun forHost(cloud: List<String>?, local: List<String>, hidden: Set<String> = emptySet()): ModVerdict {
        if (cloud == null) return ModVerdict.Ok
        val cloudNorm = comparable(cloud, hidden)
        val localNorm = comparable(local, hidden)
        val diff = ModList.diff(cloudNorm, localNorm)
        if (diff.missing.isNotEmpty()) {
            val cloudMap = parse(cloudNorm)
            val joined = missingEntries(cloudMap, diff.missing).joinToString(", ")
            return ModVerdict.Block(
                Component.translatable("permalan.mods.host_block.title"),
                listOf(
                    Component.translatable("permalan.mods.host_block.missing", joined),
                    Component.translatable("permalan.mods.host_block.hint"),
                    Component.translatable("permalan.mods.ignore_hint"),
                ),
                diff.missing,
            )
        }
        val lines = ArrayList<Component>()
        if (diff.changed.isNotEmpty()) {
            val joined = changedEntries(diff.changed).joinToString(", ")
            lines.add(Component.translatable("permalan.mods.warn.changed", joined))
            lines.add(Component.translatable("permalan.mods.warn.changed_hint"))
        }
        if (diff.extra.isNotEmpty()) {
            val localMap = parse(localNorm)
            val joined = extraEntries(diff.extra, localMap).joinToString(", ")
            lines.add(Component.translatable("permalan.mods.warn.extra", joined))
            lines.add(Component.translatable("permalan.mods.warn.extra_hint"))
        }
        if (lines.isEmpty()) return ModVerdict.Ok
        lines.add(Component.translatable("permalan.mods.ignore_hint"))
        return ModVerdict.Warn(Component.translatable("permalan.mods.warn.title"), lines, differenceKeys(diff))
    }

    private fun differenceKeys(diff: ModDiff): Set<String> =
        diff.changed.map { "${it.id}@${it.cloudVersion}>${it.localVersion}" }.toSet() + diff.extra.map { "+$it" }

    private fun formatEntry(id: String, version: String): String =
        if (version.isEmpty()) id else "$id $version"

    private fun missingEntries(cloudMap: Map<String, String>, missing: List<String>): List<String> =
        missing.map { formatEntry(it, cloudMap[it].orEmpty()) }

    private fun changedEntries(changed: List<ModChange>): List<String> =
        changed.map { "${it.id} ${it.cloudVersion} → ${it.localVersion}" }

    private fun extraEntries(extra: List<String>, localMap: Map<String, String>): List<String> =
        extra.map { formatEntry(it, localMap[it].orEmpty()) }

    private fun parse(entries: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>(entries.size)
        for (entry in entries) {
            val idx = entry.indexOf('@')
            if (idx < 0) {
                map[entry] = ""
            } else {
                map[entry.substring(0, idx)] = entry.substring(idx + 1)
            }
        }
        return map
    }
}
