// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.PermaLan
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson

data class GcStats(val manifestsDeleted: Int, val packsDeleted: Int, val bytesFreed: Long, val kept: List<Long>)

object CloudGc {
    private const val MIB = 1024L * 1024L
    private const val MIN_FREE_FLOOR_BYTES = 200L * MIB
    private const val MIN_MANIFEST_AGE_MILLIS = 2L * 60L * 60L * 1000L
    private const val HOUR_BUCKET_MILLIS = 3_600_000L
    private const val DAY_BUCKET_MILLIS = 86_400_000L
    /** Manifests younger than this are eligible for hour-bucket history protection. */
    private const val HISTORY_HOURLY_MILLIS = 48L * 60L * 60L * 1000L
    /** Manifests younger than this are eligible for UTC day-bucket history protection. */
    private const val HISTORY_DAILY_MILLIS = 14L * 24L * 60L * 60L * 1000L
    private val MANIFEST_NAME_REGEX = Regex("""^(\d+)\.json$""")

    /** Chooses how many versions to keep: maxBackups normally, minBackups when free space < max(200 MiB, 20% of total). */
    fun chooseKeep(quota: Quota, maxBackups: Int, minBackups: Int): Int {
        val threshold = maxOf(MIN_FREE_FLOOR_BYTES, quota.totalBytes / 5L)
        return if (quota.freeBytes < threshold) minBackups else maxBackups
    }

    /**
     * R4 safe deletion rule: deletes only (a) manifests older than the kept ones and (b) packs that
     * were referenced by those deleted manifests AND are not referenced by any kept manifest
     * (including the current head). Packs referenced by no manifest at all (orphans from failed
     * uploads) are never deleted. If a deleted manifest cannot be read, its packs are treated as
     * unknown and therefore stay.
     *
     * Slow-joiner safety (R5): a manifest is never deleted (nor are its packs) while it is
     * younger than [MIN_MANIFEST_AGE_MILLIS] (age = [StorageBackend.serverTimeMillis] minus the
     * manifest's createdAtMillis), because a joiner may still be downloading that generation.
     * The manifest immediately preceding the head is also always kept for the same reason.
     * A manifest whose JSON cannot be read has unknown age, so it is never deleted either.
     *
     * History rule ([history] = true): in addition to the above, a time-based history is kept
     * among readable manifests:
     * - manifests younger than [HISTORY_HOURLY_MILLIS] (48 hours): the newest (highest
     *   generation) manifest of each hour bucket, where bucket = createdAtMillis / 3_600_000;
     * - manifests younger than [HISTORY_DAILY_MILLIS] (14 days): the newest manifest of each
     *   UTC day bucket, where bucket = createdAtMillis / 86_400_000.
     * Manifests older than 14 days get no history protection. History-kept manifests are treated
     * exactly like any other kept manifest (their packs are never deleted, and an unreadable
     * kept manifest still aborts the GC). With [history] = false no history protection applies.
     */
    fun collect(
        backend: StorageBackend,
        root: String,
        head: Manifest,
        keep: Int,
        history: Boolean = false,
    ): GcStats {
        val effectiveKeep = keep.coerceAtLeast(1)
        val base = root.trimEnd('/')
        val manifestsPrefix = "$base/manifests/"
        val packsPrefix = "$base/packs/"

        val manifestEntries = listManifestEntries(backend, manifestsPrefix)

        val serverNow = backend.serverTimeMillis()
        val keptSet = initialKeptSet(manifestEntries, effectiveKeep, head)

        val readable = readManifests(backend, base, head, manifestEntries, keptSet)
            ?: return GcStats(0, 0, 0L, emptyList())

        val keptManifests = keepYoungManifests(base, head, manifestEntries, readable, keptSet, serverNow)

        if (history) {
            keepHistory(base, readable, keptSet, keptManifests, serverNow)
        }

        val referencedPacks = referencedPacks(base, keptManifests)
            ?: return GcStats(0, 0, 0L, emptyList())

        val deleted = deleteOldManifests(backend, manifestEntries, keptSet, readable)
        val manifestsDeleted = deleted.count

        val freed = deleteUnreferencedPacks(backend, packsPrefix, deleted.packs, referencedPacks)
        val packsDeleted = freed.packsDeleted
        val bytesFreed = freed.bytesFreed

        val keptSorted = keptSet.sortedDescending()
        PermaLan.LOG.info(
            "Cloud GC for {}: kept {} manifests ({}), deleted {} manifests and {} packs ({} bytes freed)",
            base,
            keptSorted.size,
            keptSorted,
            manifestsDeleted,
            packsDeleted,
            bytesFreed,
        )
        return GcStats(manifestsDeleted, packsDeleted, bytesFreed, keptSorted)
    }

    /** Lists `<generation>.json` manifests under [manifestsPrefix], newest generation first. */
    private fun listManifestEntries(backend: StorageBackend, manifestsPrefix: String): List<ManifestEntry> =
        backend.list(manifestsPrefix)
            .mapNotNull { rf ->
                val name = rf.path.substringAfterLast('/')
                val match = MANIFEST_NAME_REGEX.matchEntire(name) ?: return@mapNotNull null
                val gen = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                ManifestEntry(gen, rf)
            }
            .sortedByDescending { it.generation }

    /** The newest [effectiveKeep] generations, the head, and the manifest immediately preceding the head. */
    private fun initialKeptSet(manifestEntries: List<ManifestEntry>, effectiveKeep: Int, head: Manifest): MutableSet<Long> {
        val keptSet = manifestEntries.take(effectiveKeep).map { it.generation }.toMutableSet()
        keptSet.add(head.generation)

        // Slow-joiner safety: the manifest immediately preceding the head is always kept, because
        // a joiner that started from it may still be materializing that generation.
        manifestEntries.firstOrNull { it.generation < head.generation }?.let { keptSet.add(it.generation) }
        return keptSet
    }

    /**
     * Reads every manifest except the head (taken from memory). Unreadable non-kept manifests are
     * left out of the result (and so never deleted); returns null if a kept manifest is unreadable.
     */
    private fun readManifests(
        backend: StorageBackend,
        base: String,
        head: Manifest,
        manifestEntries: List<ManifestEntry>,
        keptSet: Set<Long>,
    ): HashMap<Long, Manifest>? {
        val readable = HashMap<Long, Manifest>()
        readable[head.generation] = head

        // First pass: read every manifest so ages are known before deciding what to delete.
        for (entry in manifestEntries) {
            if (entry.generation == head.generation) continue
            val manifest = readManifest(backend, entry.file.path)
            if (manifest == null) {
                if (entry.generation in keptSet) {
                    PermaLan.LOG.warn(
                        "Aborting cloud GC for {}: failed to read kept manifest {}",
                        base,
                        entry.file.path,
                    )
                    return null
                }
                // Its age is unknown, so the min-age rule cannot prove it unused: never delete it.
                PermaLan.LOG.warn(
                    "Cloud GC for {}: keeping unreadable manifest {} (age unknown, never deleted)",
                    base,
                    entry.file.path,
                )
                continue
            }
            readable[entry.generation] = manifest
        }
        return readable
    }

    /** Collects the kept manifests (head first) and adds manifests below the minimum age to [keptSet]. */
    private fun keepYoungManifests(
        base: String,
        head: Manifest,
        manifestEntries: List<ManifestEntry>,
        readable: Map<Long, Manifest>,
        keptSet: MutableSet<Long>,
        serverNow: Long,
    ): ArrayList<Manifest> {
        val keptManifests = ArrayList<Manifest>(keptSet.size)
        keptManifests.add(head)

        // Second pass: apply the min-age rule to readable manifests not already kept.
        for (entry in manifestEntries) {
            if (entry.generation == head.generation) continue
            val manifest = readable[entry.generation] ?: continue // unreadable manifests are never deleted
            if (entry.generation in keptSet) {
                keptManifests.add(manifest)
            } else if (serverNow - manifest.createdAtMillis < MIN_MANIFEST_AGE_MILLIS) {
                PermaLan.LOG.info(
                    "Cloud GC for {}: keeping manifest gen {} ({} ms old, below the {} ms minimum age)",
                    base,
                    entry.generation,
                    serverNow - manifest.createdAtMillis,
                    MIN_MANIFEST_AGE_MILLIS,
                )
                keptSet.add(entry.generation)
                keptManifests.add(manifest)
            }
        }
        return keptManifests
    }

    /** Keeps the newest readable manifest of each recent hour bucket and each recent UTC day bucket. */
    private fun keepHistory(
        base: String,
        readable: Map<Long, Manifest>,
        keptSet: MutableSet<Long>,
        keptManifests: MutableList<Manifest>,
        serverNow: Long,
    ) {
        val hourNewest = HashMap<Long, Manifest>()
        val dayNewest = HashMap<Long, Manifest>()
        for (manifest in readable.values) {
            val age = serverNow - manifest.createdAtMillis
            if (age < HISTORY_HOURLY_MILLIS) {
                val bucket = manifest.createdAtMillis / HOUR_BUCKET_MILLIS
                val prev = hourNewest[bucket]
                if (prev == null || manifest.generation > prev.generation) hourNewest[bucket] = manifest
            }
            if (age < HISTORY_DAILY_MILLIS) {
                val bucket = manifest.createdAtMillis / DAY_BUCKET_MILLIS
                val prev = dayNewest[bucket]
                if (prev == null || manifest.generation > prev.generation) dayNewest[bucket] = manifest
            }
        }
        for (rep in hourNewest.values + dayNewest.values) {
            if (keptSet.add(rep.generation)) {
                PermaLan.LOG.info(
                    "Cloud GC for {}: keeping manifest gen {} for history ({} ms old)",
                    base,
                    rep.generation,
                    serverNow - rep.createdAtMillis,
                )
                keptManifests.add(rep)
            }
        }
    }

    /** Packs referenced by any kept manifest; null if a kept manifest has a malformed region. */
    private fun referencedPacks(base: String, keptManifests: List<Manifest>): HashSet<String>? {
        val referencedPacks = HashSet<String>()
        for (manifest in keptManifests) {
            for (ref in manifest.files.values) {
                referencedPacks.add(ref.pack)
            }
            for (region in manifest.regions.values) {
                @Suppress("SENSELESS_COMPARISON")
                if (region.chunks == null) {
                    PermaLan.LOG.warn(
                        "Aborting cloud GC for {}: malformed region in manifest gen {}",
                        base,
                        manifest.generation,
                    )
                    return null
                }
                for (chunk in region.chunks.values) {
                    referencedPacks.add(chunk.ref.pack)
                }
            }
        }
        return referencedPacks
    }

    /** Deletes readable manifests not in [keptSet]; returns how many and the packs they referenced. */
    private fun deleteOldManifests(
        backend: StorageBackend,
        manifestEntries: List<ManifestEntry>,
        keptSet: Set<Long>,
        readable: Map<Long, Manifest>,
    ): DeletedManifests {
        val deletedManifestPacks = HashSet<String>()
        var manifestsDeleted = 0
        for (entry in manifestEntries) {
            if (entry.generation in keptSet) continue
            val old = readable[entry.generation] ?: continue // unreadable manifests are never deleted
            for (ref in old.files.values) {
                deletedManifestPacks.add(ref.pack)
            }
            for (region in old.regions.values) {
                @Suppress("SENSELESS_COMPARISON")
                if (region.chunks != null) {
                    for (chunk in region.chunks.values) {
                        deletedManifestPacks.add(chunk.ref.pack)
                    }
                }
            }
            backend.delete(entry.file.path)
            manifestsDeleted++
        }
        return DeletedManifests(manifestsDeleted, deletedManifestPacks)
    }

    /** Deletes packs referenced by a deleted manifest and by no kept manifest. */
    private fun deleteUnreferencedPacks(
        backend: StorageBackend,
        packsPrefix: String,
        deletedManifestPacks: Set<String>,
        referencedPacks: Set<String>,
    ): FreedPacks {
        var packsDeleted = 0
        var bytesFreed = 0L
        for (packFile in backend.list(packsPrefix)) {
            val packName = packFile.path.substringAfterLast('/')
            if (packName in deletedManifestPacks && packName !in referencedPacks) {
                backend.delete(packFile.path)
                packsDeleted++
                bytesFreed += packFile.size
            }
        }
        return FreedPacks(packsDeleted, bytesFreed)
    }

    /** Reads and validates a manifest; returns null (and logs) if it is missing or malformed. */
    private fun readManifest(backend: StorageBackend, path: String): Manifest? {
        return try {
            val versioned = backend.readSmall(path)
                ?: throw IllegalStateException("Missing manifest: $path")
            val json = String(versioned.bytes, Charsets.UTF_8)
            // fromJson throws on empty input (Kotlin null check on Gson's result), caught below.
            val parsed = ManifestJson.fromJson(json)
            // Gson can bypass Kotlin non-null checks when fields are missing from malformed JSON.
            @Suppress("SENSELESS_COMPARISON")
            if (parsed.files == null || parsed.regions == null) {
                throw IllegalStateException("Incomplete manifest JSON: $path")
            }
            parsed
        } catch (e: Exception) {
            PermaLan.LOG.warn("Cloud GC could not read manifest {}: {}", path, e.message)
            null
        }
    }

    private data class ManifestEntry(val generation: Long, val file: RemoteFile)

    private data class DeletedManifests(val count: Int, val packs: Set<String>)

    private data class FreedPacks(val packsDeleted: Int, val bytesFreed: Long)
}
