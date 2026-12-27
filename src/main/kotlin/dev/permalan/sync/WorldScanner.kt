// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.RegionCodec
import java.nio.file.Files
import java.nio.file.Path

/** Scan the world directory into sorted relative '/' paths. */
object WorldScanner {

    data class ScanResult(val looseFiles: List<String>, val regionFiles: List<String>)

    private val REGION_PARENT_DIRS = setOf("region", "entities", "poi")

    fun scan(worldDir: Path): ScanResult {
        val loose = ArrayList<String>()
        val regions = ArrayList<String>()
        Files.walk(worldDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { file ->
                val rel = worldDir.relativize(file).joinToString("/") { it.toString() }
                if (isExcluded(rel, file)) return@forEach
                if (isRegionFile(file)) regions.add(rel) else loose.add(rel)
            }
        }
        loose.sort()
        regions.sort()
        return ScanResult(loose, regions)
    }

    /** Mod atomic-write temp files (e.g., Lootr writes tmp_<uuid>.dat before renaming). */
    internal fun isTransientName(name: String): Boolean = name.startsWith("tmp_") && name.endsWith(".dat")

    private fun isExcluded(rel: String, file: Path): Boolean {
        val name = file.fileName.toString()
        if (name == "session.lock") return true
        if (name.endsWith(".tmp")) return true
        if (isTransientName(name)) return true
        if (rel == "permalan" || rel.startsWith("permalan/")) return true
        // Distant Horizons LOD cache (and its -wal/-shm files): tens of MB per dimension, rebuilt by
        // DH on its own, and written while we copy it, so an uploaded copy can be inconsistent.
        if (name.startsWith("DistantHorizons.sqlite")) return true
        if (isVoxy(rel)) return true
        return false
    }

    /** Voxy's far terrain, which it keeps in the world of a host: a database of many MB, locked while the game runs. */
    internal fun isVoxy(rel: String): Boolean = rel == "voxy" || rel.startsWith("voxy/")

    private fun isRegionFile(file: Path): Boolean {
        val parentName = file.parent?.fileName?.toString() ?: return false
        if (parentName !in REGION_PARENT_DIRS) return false
        val name = file.fileName.toString()
        if (RegionCodec.parseRegionFileName(name) == null) return false
        return Files.size(file) > 0L
    }
}
