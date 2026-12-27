// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

/**
 * Rewrites mostly-dead packs referenced by a manifest into fresh packs, so joiners download
 * roughly the live world size instead of the accumulated history.
 */
object PackCompactor {

    data class Plan(
        val packs: List<String>,
        val liveBytes: Long,
        val deadBytes: Long,
        val totalBytes: Long,
    )

    private const val MIN_DEAD_BYTES = 1L shl 20

    /** Distinct (offset, length) ranges referenced in each pack across files and all chunks. */
    private fun liveBytesByPack(manifest: Manifest): Map<String, Long> {
        val seen = HashSet<Triple<String, Long, Int>>()
        val live = HashMap<String, Long>()
        fun add(ref: ItemRef) {
            if (!seen.add(Triple(ref.pack, ref.offset, ref.length))) return
            live[ref.pack] = (live[ref.pack] ?: 0L) + ref.length.toLong()
        }
        for (ref in manifest.files.values) add(ref)
        for (region in manifest.regions.values) {
            for (chunk in region.chunks.values) add(chunk.ref)
        }
        return live
    }

    /**
     * liveBytes(pack) = sum of lengths of DISTINCT (offset,length) refs into that pack across manifest.files and all chunks.
     * Only packs present in [packSizes] (local cache) and NOT starting with "${manifest.generation}-" are candidates.
     * Trigger only if (sum of dead bytes over ALL referenced packs known in packSizes) >= minDeadRatio * (sum of their sizes)
     * AND that dead sum >= 1 MiB. Candidates: packs with live/size < packLiveRatioMax, sorted by live ratio ascending,
     * taken while cumulative liveBytes <= maxRewriteBytes (always allow at least the first). Return null if no trigger/candidates.
     */
    fun plan(
        manifest: Manifest,
        packSizes: Map<String, Long>,
        minDeadRatio: Double = 0.30,
        packLiveRatioMax: Double = 0.5,
        maxRewriteBytes: Long = 64L shl 20,
    ): Plan? {
        val liveByPack = liveBytesByPack(manifest)
        val referencedKnown = liveByPack.keys.filter { it in packSizes }
        if (referencedKnown.isEmpty()) return null

        var totalSize = 0L
        var totalLive = 0L
        for (pack in referencedKnown) {
            totalSize += packSizes.getValue(pack)
            totalLive += liveByPack.getValue(pack)
        }
        val totalDead = (totalSize - totalLive).coerceAtLeast(0L)
        if (totalDead < MIN_DEAD_BYTES) return null
        if (totalSize <= 0L || totalDead.toDouble() < minDeadRatio * totalSize.toDouble()) return null

        val currentPrefix = "${manifest.generation}-"
        val candidates = referencedKnown
            .filter { !it.startsWith(currentPrefix) }
            .mapNotNull { pack ->
                val size = packSizes.getValue(pack)
                if (size <= 0L) return@mapNotNull null
                val live = liveByPack.getValue(pack)
                val ratio = live.toDouble() / size.toDouble()
                if (ratio >= packLiveRatioMax) return@mapNotNull null
                Triple(pack, live, size)
            }
            .sortedBy { (_, live, size) -> live.toDouble() / size.toDouble() }
        if (candidates.isEmpty()) return null

        val selected = ArrayList<Triple<String, Long, Long>>()
        var selectedLive = 0L
        var selectedTotal = 0L
        for (c in candidates) {
            if (selected.isNotEmpty() && selectedLive + c.second > maxRewriteBytes) break
            selected.add(c)
            selectedLive += c.second
            selectedTotal += c.third
        }
        if (selected.isEmpty()) return null
        val selectedDead = (selectedTotal - selectedLive).coerceAtLeast(0L)
        return Plan(
            packs = selected.map { it.first },
            liveBytes = selectedLive,
            deadBytes = selectedDead,
            totalBytes = selectedTotal,
        )
    }

    /** Copies every blob referenced from plan.packs into [writer] (once per distinct (pack,offset,length)), returns the
     *  manifest with those refs replaced by the new refs (all other fields unchanged; keep any extra ItemRef fields via copy()). */
    fun apply(manifest: Manifest, plan: Plan, source: BlobSource, writer: PackWriter): Manifest {
        val planPacks = plan.packs.toSet()
        val rewritten = HashMap<Triple<String, Long, Int>, ItemRef>()
        fun remap(ref: ItemRef): ItemRef {
            if (ref.pack !in planPacks) return ref
            val key = Triple(ref.pack, ref.offset, ref.length)
            val existing = rewritten[key]
            if (existing != null) {
                return ref.copy(pack = existing.pack, offset = existing.offset, length = existing.length)
            }
            val bytes = source.read(ref)
            val added = writer.add(bytes, ref.hash)
            rewritten[key] = added
            return ref.copy(pack = added.pack, offset = added.offset, length = added.length)
        }

        val files = LinkedHashMap<String, ItemRef>(manifest.files.size)
        for ((rel, ref) in manifest.files) {
            files[rel] = remap(ref)
        }
        val regions = LinkedHashMap<String, RegionManifest>(manifest.regions.size)
        for ((rel, region) in manifest.regions) {
            val chunks = LinkedHashMap<Int, ChunkRef>(region.chunks.size)
            for ((index, chunk) in region.chunks) {
                chunks[index] = chunk.copy(ref = remap(chunk.ref))
            }
            regions[rel] = region.copy(chunks = chunks)
        }
        return manifest.copy(files = files, regions = regions)
    }
}
