// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.DevFlags
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import dev.permalan.sync.region.SameChunk
import dev.hopline.util.Hashing
import java.nio.file.Files
import java.nio.file.Path

data class SnapshotStats(
    val filesTotal: Int,
    val filesChanged: Int,
    val chunksTotal: Int,
    val chunksChanged: Int,
    val bytesWritten: Long,
    val warnings: List<String>,
)

data class SnapshotResult(val manifest: Manifest, val packs: List<Path>, val stats: SnapshotStats)

/** [oldPacks] has the packs of earlier copies, as far as this computer has them: see [SameChunk]. */
class SnapshotBuilder(private val maxPackBytes: Long = 64L shl 20, private val oldPacks: Path? = null) {

    fun build(
        worldDir: Path,
        previous: Manifest?,
        generation: Long,
        packOutDir: Path,
        nowMillis: Long = System.currentTimeMillis(),
    ): SnapshotResult {
        val scan = WorldScanner.scan(worldDir)
        val writer = PackWriter(generation, packOutDir, maxPackBytes)
        val warnings = ArrayList<String>()
        var filesChanged = 0
        var chunksTotal = 0
        var chunksChanged = 0
        var bytesWritten = 0L

        val compressLoose = DevFlags.compressLooseFiles()
        val files = LinkedHashMap<String, ItemRef>()
        for (rel in scan.looseFiles) {
            val bytes = Files.readAllBytes(worldDir.resolve(rel))
            val contentHash = Hashing.sha256Hex(bytes)
            val prevRef = previous?.files?.get(rel)
            // Compare content hashes so switching compression modes does not re-upload unchanged files.
            if (prevRef != null && (prevRef.contentHash ?: prevRef.hash) == contentHash) {
                files[rel] = prevRef
            } else {
                val compressed = if (compressLoose && isCompressibleLoose(rel, bytes)) {
                    val candidate = BlobCodec.deflate(bytes)
                    // Keep the compressed blob only when it saves at least 10%.
                    if (candidate.size.toLong() * 10L < bytes.size.toLong() * 9L) candidate else null
                } else null
                val ref = if (compressed != null) {
                    writer.add(compressed, Hashing.sha256Hex(compressed))
                        .copy(enc = BlobCodec.ENC_DEFLATE, contentHash = contentHash)
                } else {
                    writer.add(bytes, contentHash)
                }
                files[rel] = ref
                filesChanged++
                bytesWritten += ref.length
            }
        }

        val regions = LinkedHashMap<String, RegionManifest>()
        for (rel in scan.regionFiles) {
            val data = RegionCodec.read(worldDir.resolve(rel))
            warnings.addAll(data.warnings.map { "$rel: $it" })
            val prevChunks = previous?.regions?.get(rel)?.chunks
            val chunks = LinkedHashMap<Int, ChunkRef>()
            for (entry in data.entries) {
                chunksTotal++
                val hash = entry.contentHash()
                val old = prevChunks?.get(entry.index)
                if (old != null &&
                    old.compressionType == entry.compressionType &&
                    old.external == entry.external &&
                    (old.ref.hash == hash || onlyStoredAgain(rel, old, entry))
                ) {
                    chunks[entry.index] = ChunkRef(entry.timestamp, entry.compressionType, entry.external, old.ref)
                } else {
                    // Stored blob = [compressionType byte, external flag byte] + payload,
                    // so sha256(stored bytes) == entry.contentHash().
                    val blob = ByteArray(entry.payload.size + 2)
                    blob[0] = entry.compressionType.toByte()
                    blob[1] = if (entry.external) 1 else 0
                    System.arraycopy(entry.payload, 0, blob, 2, entry.payload.size)
                    val ref = writer.add(blob, hash)
                    chunks[entry.index] = ChunkRef(entry.timestamp, entry.compressionType, entry.external, ref)
                    chunksChanged++
                    bytesWritten += entry.payload.size
                }
            }
            regions[rel] = RegionManifest(chunks)
        }

        val packs = writer.close()
        // Version 2 whenever any stored blob uses an ItemRef.enc encoding (kept refs may still carry one).
        val formatVersion = if (files.values.any { it.enc != null }) 2 else 1
        val manifest = Manifest(
            formatVersion = formatVersion,
            generation = generation,
            parentGeneration = previous?.generation,
            createdAtMillis = nowMillis,
            files = files,
            regions = regions,
        )
        val stats = SnapshotStats(
            filesTotal = scan.looseFiles.size,
            filesChanged = filesChanged,
            chunksTotal = chunksTotal,
            chunksChanged = chunksChanged,
            bytesWritten = bytesWritten,
            warnings = warnings,
        )
        return SnapshotResult(manifest, packs, stats)
    }

    /** Whether nothing but the time of the chunk is different from the copy in the cloud. */
    private fun onlyStoredAgain(rel: String, old: ChunkRef, entry: ChunkEntry): Boolean {
        if (oldPacks == null || entry.external || rel.substringBeforeLast('/', "").substringAfterLast('/') != "region") return false
        if (!Files.isRegularFile(oldPacks.resolve(old.ref.pack))) return false
        val stored = try {
            LocalPackStore(oldPacks).read(old.ref)
        } catch (_: Exception) {
            return false
        }
        return stored.size > 2 && SameChunk.same(stored.copyOfRange(2, stored.size), entry.payload, entry.compressionType)
    }

    private fun isCompressibleLoose(rel: String, bytes: ByteArray): Boolean {
        if (bytes.size <= 512) return false
        val name = rel.substringAfterLast('/').lowercase()
        return COMPRESSED_EXTENSION_EXCLUDES.none { name.endsWith(it) }
    }

    private companion object {
        val COMPRESSED_EXTENSION_EXCLUDES = listOf(".dat", ".dat_old", ".mca", ".gz", ".zip", ".png", ".jpg", ".ogg")
    }
}
