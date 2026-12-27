// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import java.nio.file.Files
import java.nio.file.Path

object WorldMaterializer {

    fun materialize(manifest: Manifest, targetDir: Path, source: BlobSource) {
        if (manifest.formatVersion > SUPPORTED_FORMAT_VERSION) {
            throw UnsupportedWorldFormatException(manifest.formatVersion)
        }
        if (Files.exists(targetDir)) {
            require(Files.isDirectory(targetDir)) { "Target exists and is not a directory: $targetDir" }
            val empty = Files.list(targetDir).use { !it.findFirst().isPresent }
            require(empty) { "Target directory must be empty: $targetDir" }
        } else {
            Files.createDirectories(targetDir)
        }

        // What the files are is checked here too, blob by blob.
        Parallel.inOrder(manifest.files.entries, { (rel, ref) ->
            val target = targetDir.resolve(rel)
            target.parent?.let { Files.createDirectories(it) }
            Files.write(target, BlobCodec.decode(ref.enc, source.read(ref)))
        }) { _, _ -> }

        Parallel.inOrder(manifest.regions.entries, { (rel, region) ->
            val entries = ArrayList<ChunkEntry>()
            for ((index, chunk) in region.chunks) {
                val blob = BlobCodec.decode(chunk.ref.enc, source.read(chunk.ref))
                if (blob.size < 2 || blob[0] != chunk.compressionType.toByte() ||
                    blob[1] != (if (chunk.external) 1.toByte() else 0.toByte())
                ) {
                    throw IllegalStateException("Chunk blob header mismatch for index $index in $rel")
                }
                entries.add(
                    ChunkEntry(
                        index = index,
                        timestamp = chunk.timestamp,
                        compressionType = chunk.compressionType,
                        external = chunk.external,
                        payload = blob.copyOfRange(2, blob.size),
                    )
                )
            }
            RegionCodec.write(targetDir.resolve(rel), entries)
        }) { _, _ -> }
    }
}
