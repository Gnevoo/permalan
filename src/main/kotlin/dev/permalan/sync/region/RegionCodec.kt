// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import dev.hopline.util.toHex
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Header size of an Anvil region file: 4096 bytes of locations + 4096 bytes of timestamps. */
private const val HEADER_SIZE = 8192
private const val SECTOR_SIZE = 4096
private const val SECTOR_COUNT = 1024

/** The most sectors a location can say. */
private const val MAX_SECTORS = 255

/**
 * Forge 1.12.2 to 1.14.4 also writes chunks of more sectors than that: the location says 255, and the chunk's own length
 * how many there are. Minecraft 1.15 puts such a chunk in a file of its own, and Fabric 1.14.4 cannot read it.
 * Forge up to 1.11.2 does not write such a chunk at all, as the game itself.
 */
private const val LONG_CHUNKS: Boolean =
    //? if >=1.12 && <1.15 && forge {
    /*true
    *///?} else
    false

data class ChunkEntry(
    val index: Int,
    val timestamp: Int,
    val compressionType: Int,
    val external: Boolean,
    val payload: ByteArray,
) {
    val localX: Int get() = index and 31
    val localZ: Int get() = index shr 5

    /** SHA-256 hex of [compressionType byte, external flag byte, payload]. */
    fun contentHash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(compressionType.toByte())
        digest.update(if (external) 1.toByte() else 0.toByte())
        digest.update(payload)
        return digest.digest().toHex()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChunkEntry) return false
        return index == other.index &&
            timestamp == other.timestamp &&
            compressionType == other.compressionType &&
            external == other.external &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = index
        result = 31 * result + timestamp
        result = 31 * result + compressionType
        result = 31 * result + external.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class RegionData(val entries: List<ChunkEntry>, val warnings: List<String>)

object RegionCodec {

    private val REGION_FILE_NAME = Regex("^r\\.(-?\\d+)\\.(-?\\d+)\\.mca$")

    fun read(bytes: ByteArray): RegionData {
        if (bytes.size < HEADER_SIZE) {
            val warnings = if (bytes.isNotEmpty()) {
                listOf("Region data truncated: ${bytes.size} bytes (header needs $HEADER_SIZE); no entries read")
            } else {
                emptyList()
            }
            return RegionData(emptyList(), warnings)
        }

        val entries = ArrayList<ChunkEntry>()
        val warnings = ArrayList<String>()

        for (index in 0 until SECTOR_COUNT) {
            val location = readInt(bytes, index * 4)
            val offset = (location ushr 8) and 0xFFFFFF
            val count = location and 0xFF
            if (offset == 0 && count == 0) continue
            if (offset < 2 || count == 0) { // sectors 0-1 are the header
                warnings.add("Chunk index $index: invalid location (offset=$offset, count=$count); skipped")
                continue
            }

            val start = offset.toLong() * SECTOR_SIZE
            if (start + 5 > bytes.size) {
                warnings.add(
                    "Chunk index $index: offset $offset (byte $start) is outside file (${bytes.size} bytes); skipped"
                )
                continue
            }

            val length = readInt(bytes, start.toInt())
            val totalSize = 4L + length.toLong()
            val oversized = LONG_CHUNKS && count == MAX_SECTORS
            if (length < 1 || (!oversized && totalSize > count.toLong() * SECTOR_SIZE) || start + totalSize > bytes.size) {
                warnings.add(
                    "Chunk index $index: corrupt length $length for $count sector(s) at offset $offset; skipped"
                )
                continue
            }

            val timestamp = readInt(bytes, 4096 + index * 4)
            val rawCompression = bytes[(start + 4).toInt()].toInt() and 0xFF
            val external = (rawCompression and 0x80) != 0
            val compressionType = rawCompression and 0x7F
            val payloadStart = (start + 5).toInt()
            val payloadEnd = (start + 4 + length).toInt()
            val payload = bytes.copyOfRange(payloadStart, payloadEnd)

            entries.add(
                ChunkEntry(
                    index = index,
                    timestamp = timestamp,
                    compressionType = compressionType,
                    external = external,
                    payload = if (external) ByteArray(0) else payload,
                )
            )
        }

        return RegionData(entries, warnings)
    }

    fun read(path: Path): RegionData = read(Files.readAllBytes(path))

    /** Writes a compact, valid region: header + chunks in ascending index order, each padded to 4096-byte sectors. */
    fun write(entries: List<ChunkEntry>): ByteArray {
        val seen = HashSet<Int>()
        for (entry in entries) {
            require(entry.index in 0 until SECTOR_COUNT) {
                "Chunk index ${entry.index} is outside 0..${SECTOR_COUNT - 1}"
            }
            require(seen.add(entry.index)) { "Duplicate chunk index ${entry.index}" }
        }

        val sorted = entries.sortedBy { it.index }
        val header = ByteArray(HEADER_SIZE)
        var nextSector = 2 // header occupies sectors 0 and 1

        val body = java.io.ByteArrayOutputStream()
        for (entry in sorted) {
            val total = 5 + entry.payload.size
            var sectors = (total + SECTOR_SIZE - 1) / SECTOR_SIZE
            // From 255 on Forge counts them itself, always with one more after a full sector
            if (LONG_CHUNKS && sectors >= MAX_SECTORS) sectors = total / SECTOR_SIZE + 1
            if (sectors > MAX_SECTORS && !LONG_CHUNKS) {
                throw IllegalArgumentException(
                    "Chunk index ${entry.index} requires $sectors sectors (max 255); " +
                        "external storage is not supported by write"
                )
            }
            if (nextSector + sectors > 0xFFFFFF) {
                throw IllegalArgumentException("Region too large: sector offset exceeds 24-bit limit")
            }

            val location = (nextSector shl 8) or minOf(sectors, MAX_SECTORS)
            writeInt(header, entry.index * 4, location)
            writeInt(header, 4096 + entry.index * 4, entry.timestamp)

            val length = 1 + entry.payload.size
            body.write(intToBytes(length))
            val compressionByte = (entry.compressionType and 0x7F) or (if (entry.external) 0x80 else 0)
            body.write(compressionByte)
            body.write(entry.payload)
            val padding = sectors * SECTOR_SIZE - total
            if (padding > 0) body.write(ByteArray(padding))

            nextSector += sectors
        }

        val out = ByteArray(HEADER_SIZE + body.size())
        System.arraycopy(header, 0, out, 0, HEADER_SIZE)
        val bodyBytes = body.toByteArray()
        System.arraycopy(bodyBytes, 0, out, HEADER_SIZE, bodyBytes.size)
        return out
    }

    fun write(path: Path, entries: List<ChunkEntry>) {
        val bytes = write(entries)
        val parent = path.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: path.toAbsolutePath().parent, "region-", ".tmp")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            try {
                Files.deleteIfExists(temp)
            } catch (_: IOException) {
            }
            throw e
        }
    }

    /** Region coords from a file name like "r.-3.7.mca" -> Pair(-3, 7); null if not matching. */
    fun parseRegionFileName(name: String): Pair<Int, Int>? {
        val match = REGION_FILE_NAME.matchEntire(name) ?: return null
        val rx = match.groupValues[1].toIntOrNull() ?: return null
        val rz = match.groupValues[2].toIntOrNull() ?: return null
        return rx to rz
    }

    /** Absolute chunk coords of an entry in region (rx, rz). */
    fun chunkCoords(rx: Int, rz: Int, index: Int): Pair<Int, Int> =
        (rx * 32 + (index and 31)) to (rz * 32 + (index shr 5))

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun intToBytes(value: Int) = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun writeInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }
}
