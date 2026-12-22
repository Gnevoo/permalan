package dev.permalan.mods

import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.host.ModChange
import dev.permalan.host.ModList
import net.minecraft.network.chat.Component
import java.io.IOException

sealed class ModVerdict {
    object Ok : ModVerdict()
    data class Warn(
        val title: Component,
        val lines: List<Component>,
        /** The same mods, in other versions. */
        val onlyVersions: Boolean = false,
    ) : ModVerdict()
    data class Block(
        val title: Component,
        val lines: List<Component>,
        val missingIds: List<String> = emptyList(),
    ) : ModVerdict()
}

data class CloudMods(val mods: List<String>, val nested: Set<String>, val client: Set<String> = emptySet())

object ModCheck {
    private val DROPPED_IDS = setOf("java", "minecraft", "fabricloader", "mixinextras", "neoforge")
    private val KEPT_FABRIC_IDS = setOf("fabric-api", "fabric-language-kotlin")

    fun normalize(list: List<String>): List<String> = list.filter { entry ->
        val id = entry.substringBefore('@')
        if (id in DROPPED_IDS) return@filter false
        if (id.startsWith("fabric-") && id !in KEPT_FABRIC_IDS) return@filter false
        true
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

    fun readCloud(backend: StorageBackend, cloudId: String): CloudMods? {
        val pre = prefetched.remove(cloudId)
        if (pre != null && System.currentTimeMillis() - pre.at < PREFETCH_MAX_AGE_MS) {
            try {
                return pre.future.get(60, java.util.concurrent.TimeUnit.SECONDS)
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
            PermaLan.LOG.warn("Could not read mods.json: {}", e.message)
            null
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
        val cloudNorm = normalize(cloud.filter { it.substringBefore('@') !in hidden })
        val localNorm = normalize(local.filter { it.substringBefore('@') !in hidden })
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
                onlyVersions = true,
            )
        }
        return ModVerdict.Ok
    }

    fun forHost(cloud: List<String>?, local: List<String>, hidden: Set<String> = emptySet()): ModVerdict {
        if (cloud == null) return ModVerdict.Ok
        val cloudNorm = normalize(cloud.filter { it.substringBefore('@') !in hidden })
        val localNorm = normalize(local.filter { it.substringBefore('@') !in hidden })
        val diff = ModList.diff(cloudNorm, localNorm)
        if (diff.missing.isNotEmpty()) {
            val cloudMap = parse(cloudNorm)
            val joined = missingEntries(cloudMap, diff.missing).joinToString(", ")
            return ModVerdict.Block(
                Component.translatable("permalan.mods.host_block.title"),
                listOf(
                    Component.translatable("permalan.mods.host_block.missing", joined),
                    Component.translatable("permalan.mods.host_block.hint"),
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
        return ModVerdict.Warn(Component.translatable("permalan.mods.warn.title"), lines, onlyVersions = diff.extra.isEmpty())
    }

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
