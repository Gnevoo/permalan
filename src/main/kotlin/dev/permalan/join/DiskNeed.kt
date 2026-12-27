// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.sync.Manifest
import dev.permalan.sync.region.RegionCodec

/** What a world of the cloud takes on this computer: [download], the packs that are not here yet, and the [folder] made of them. */
class DiskNeed(val download: Long, val folder: Long) {
    /** To play here, when [staging] of the copy for the cloud is there already: that one is as big as the world. */
    fun toHost(staging: Long): Long = download + folder + (folder - staging).coerceAtLeast(0L) + SPARE_BYTES

    companion object {
        /** For the land that is still to be discovered, and for the computer itself. */
        const val SPARE_BYTES = 1L shl 30

        /** Text and the like: how many times smaller it is in the cloud, which does not say how big it was. */
        private const val DEFLATED = 6L

        fun folderOf(manifest: Manifest): Long =
            manifest.files.values.sumOf { if (it.enc == null) it.length.toLong() else it.length * DEFLATED } +
                manifest.regions.values.sumOf { r -> RegionCodec.fileSize(r.chunks.values.map { it.ref.length - 2 }) }
    }
}
