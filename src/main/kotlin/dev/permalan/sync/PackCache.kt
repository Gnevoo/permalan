// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.PermaLan
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

object PackCache {

    /** Names of packs referenced by [manifest] (files + region chunks with length > 0). */
    fun referencedPacks(manifest: Manifest): Set<String> {
        val packs = LinkedHashSet<String>()
        for (ref in manifest.files.values) {
            if (ref.length > 0) {
                packs.add(ref.pack)
            }
        }
        for (region in manifest.regions.values) {
            for (chunk in region.chunks.values) {
                if (chunk.ref.length > 0) {
                    packs.add(chunk.ref.pack)
                }
            }
        }
        return packs
    }

    /**
     * Deletes "*.pack" files in [dir] not referenced by [manifest]; ignores other files and
     * temp files starting with "."; returns bytes freed. Never throws (log warn).
     */
    fun prune(dir: Path, manifest: Manifest): Long {
        try {
            if (!Files.isDirectory(dir)) return 0L
            val keep = referencedPacks(manifest)
            val entries = Files.list(dir).use { it.collect(Collectors.toList()) }
            var freed = 0L
            for (path in entries) {
                try {
                    val name = path.fileName.toString()
                    if (name.startsWith(".") || !name.endsWith(".pack")) continue
                    if (!Files.isRegularFile(path)) continue
                    if (name in keep) continue
                    val size = try {
                        Files.size(path)
                    } catch (_: Exception) {
                        0L
                    }
                    if (Files.deleteIfExists(path)) {
                        freed += size
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Could not prune pack {}: {}", path, e.toString())
                }
            }
            return freed
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not prune pack cache {}: {}", dir, e.toString())
            return 0L
        }
    }
}
