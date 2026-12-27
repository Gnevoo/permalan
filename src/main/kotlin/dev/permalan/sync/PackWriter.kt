// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path

/**
 * Writes blobs into pack files named "${generation}-${seq}${tag}.pack" inside [outputDir].
 * [tag]: two computers that both take themselves for the host never write over each other's packs in the cloud.
 * Rolls over to a new pack when the current pack would exceed [maxPackBytes];
 * a single blob larger than the limit gets its own pack. The first ones are smaller, so that a copy of any size goes up
 * and down in several parts at the same time. Not where one file may be very large: there the number of files counts.
 */
class PackWriter(
    private val generation: Long,
    private val outputDir: Path,
    private val maxPackBytes: Long = 64L shl 20,
    firstSeq: Int = 0,
    private val tag: String = "",
) {
    private var seq = firstSeq
    private var currentPackName: String? = null
    private var currentStream: OutputStream? = null
    private var currentSize: Long = 0L
    private val packs = ArrayList<Path>()

    private val limit: Long
        get() = if (packs.size <= PARTS && maxPackBytes <= MANY_FILES) minOf(maxPackBytes, PART_BYTES) else maxPackBytes

    private fun nextName() = "$generation-${seq++}$tag.pack"

    private fun openPack() {
        val name = nextName()
        Files.createDirectories(outputDir)
        val path = outputDir.resolve(name)
        val out = BufferedOutputStream(Files.newOutputStream(path), 1 shl 16)
        currentPackName = name
        currentStream = out
        currentSize = 0L
        packs.add(path)
    }

    private fun closeCurrentPack() {
        currentStream?.close()
        currentStream = null
        currentPackName = null
        currentSize = 0L
    }

    fun add(bytes: ByteArray, hash: String): ItemRef {
        if (bytes.isEmpty()) {
            // Zero-length blob: no bytes need to be written; still return a valid ref.
            val packName = currentPackName ?: nextName()
            return ItemRef(packName, currentSize, 0, hash)
        }
        if (currentStream != null && currentSize > 0 && currentSize + bytes.size > limit) {
            closeCurrentPack()
        }
        if (currentStream == null) openPack()
        val offset = currentSize
        val packName = currentPackName!!
        currentStream!!.write(bytes)
        currentSize += bytes.size
        val ref = ItemRef(packName, offset, bytes.size, hash)
        if (currentSize > limit) {
            // Oversized single blob: its own pack is complete now.
            closeCurrentPack()
        }
        return ref
    }

    /** Closes the current pack and returns the paths of all non-empty packs written. */
    fun close(): List<Path> {
        closeCurrentPack()
        val result = ArrayList<Path>()
        for (path in packs) {
            if (Files.exists(path)) {
                if (Files.size(path) > 0L) {
                    result.add(path)
                } else {
                    Files.deleteIfExists(path)
                }
            }
        }
        packs.clear()
        return result
    }

    private companion object {
        const val PARTS = 12
        const val PART_BYTES = 8L shl 20
        const val MANY_FILES = 64L shl 20
    }
}
