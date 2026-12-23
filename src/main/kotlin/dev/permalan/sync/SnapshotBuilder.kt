package dev.permalan.sync

import dev.permalan.DevFlags
import dev.permalan.sync.region.RegionCodec
import dev.permalan.sync.region.RegionData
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

/**
 * How the files were when they were read for the copy [generation]: the same rule by which the mirror of the world
 * decides what to copy.
 */
class FileStamps(val generation: Long, val files: Map<String, Stamp>) {
    data class Stamp(val size: Long, val modifiedMillis: Long)

    companion object {
        fun of(file: Path) = Stamp(Files.size(file), Files.getLastModifiedTime(file).toMillis())
    }
}

data class SnapshotResult(val manifest: Manifest, val packs: List<Path>, val stats: SnapshotStats, val stamps: FileStamps)

class SnapshotBuilder(private val maxPackBytes: Long = 64L shl 20) {

    fun build(
        worldDir: Path,
        previous: Manifest?,
        generation: Long,
        packOutDir: Path,
        nowMillis: Long = System.currentTimeMillis(),
        known: FileStamps? = null,
    ): SnapshotResult {
        // Files that are as they were when [previous] was made need not be read again.
        val same = known?.takeIf { previous != null && it.generation == previous.generation }
        val stamps = HashMap<String, FileStamps.Stamp>()
        fun unchanged(rel: String): Boolean {
            val stamp = FileStamps.of(worldDir.resolve(rel))
            stamps[rel] = stamp
            return same != null && same.files[rel] == stamp
        }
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
            val before = previous?.files?.get(rel)
            if (unchanged(rel) && before != null) {
                files[rel] = before
                continue
            }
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
        Parallel.inOrder<String, Pair<RegionData, List<String>>?>(scan.regionFiles, { rel ->
            val before = previous?.regions?.get(rel)
            // Its stamp first: if it changes while being read, the next time it is read again.
            if (synchronized(stamps) { unchanged(rel) } && before != null) {
                null
            } else {
                val data = RegionCodec.read(worldDir.resolve(rel))
                data to data.entries.map { it.contentHash() }
            }
        }) { rel, read ->
            if (read == null) {
                val before = previous!!.regions.getValue(rel)
                chunksTotal += before.chunks.size
                regions[rel] = before
                return@inOrder
            }
            val (data, hashes) = read
            warnings.addAll(data.warnings.map { "$rel: $it" })
            val prevChunks = previous?.regions?.get(rel)?.chunks
            val chunks = LinkedHashMap<Int, ChunkRef>()
            for ((i, entry) in data.entries.withIndex()) {
                chunksTotal++
                val hash = hashes[i]
                val old = prevChunks?.get(entry.index)
                if (old != null &&
                    old.ref.hash == hash &&
                    old.compressionType == entry.compressionType &&
                    old.external == entry.external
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
        return SnapshotResult(manifest, packs, stats, FileStamps(generation, stamps))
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
