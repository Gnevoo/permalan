// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import dev.permalan.util.skipFully

/** B53: checks that each chunk stored in a region file belongs to the slot it is stored in. */
object ChunkPosCheck {
    /** Problems found in the region file at [path] (empty = fine). [kind] = "region" or "entities". */
    fun problems(path: Path, kind: String): List<String> {
        val name = path.fileName?.toString() ?: return emptyList()
        val (rx, rz) = RegionCodec.parseRegionFileName(name) ?: return emptyList()
        val bytes = try {
            Files.readAllBytes(path)
        } catch (e: IOException) {
            return listOf("unreadable: ${e.javaClass.simpleName}")
        }
        return problems(bytes, rx, rz, kind)
    }

    /** Same for bytes (testable). Region coords come from the file name via RegionCodec.parseRegionFileName. */
    fun problems(bytes: ByteArray, rx: Int, rz: Int, kind: String): List<String> {
        val data = try {
            RegionCodec.read(bytes)
        } catch (e: Exception) {
            return listOf("unreadable: ${e.javaClass.simpleName}")
        }
        val problems = ArrayList<String>()
        for (entry in data.entries) {
            if (entry.external) continue
            val nbt = try {
                decompress(entry.payload, entry.compressionType)
            } catch (e: Exception) {
                problems.add("slot ${entry.index}: corrupt (${e.javaClass.simpleName})")
                continue
            } ?: continue
            val position = try {
                readPosition(nbt, kind)
            } catch (e: Exception) {
                problems.add("slot ${entry.index}: corrupt (${e.javaClass.simpleName})")
                continue
            } ?: continue
            val (ex, ez) = RegionCodec.chunkCoords(rx, rz, entry.index)
            if (position.first != ex || position.second != ez) {
                problems.add("slot ${entry.index}: holds chunk ${position.first},${position.second}, expected $ex,$ez")
            }
        }
        return problems
    }

    /** "region" for a *.mca file in a "region" dir, "entities" for a file in an "entities" dir, else null. */
    fun kindOf(relPath: Path): String? {
        val parent = relPath.parent?.fileName?.toString() ?: return null
        val name = relPath.fileName?.toString() ?: return null
        return when {
            name.endsWith(".mca") && parent == "region" -> "region"
            parent == "entities" -> "entities"
            else -> null
        }
    }

    /** Null for compression types we do not understand (4 = LZ4, 127 = custom, ...). */
    internal fun decompress(payload: ByteArray, compressionType: Int): ByteArray? = when (compressionType) {
        1 -> GZIPInputStream(ByteArrayInputStream(payload)).use { it.readBytes() }
        2 -> InflaterInputStream(ByteArrayInputStream(payload)).use { it.readBytes() }
        3 -> payload
        else -> null
    }

    /**
     * Chunk position from an NBT payload, or null when the position tags are missing. It is at the root of the
     * chunk since Minecraft 1.18, and inside its "Level" compound before.
     */
    private fun readPosition(nbt: ByteArray, kind: String): Pair<Int, Int>? {
        val input = DataInputStream(ByteArrayInputStream(nbt))
        val rootType = input.readUnsignedByte()
        if (rootType != 10) throw IOException("root tag is not a compound (type $rootType)")
        skipString(input)
        return readPositionTags(input, kind, root = true)
    }

    /** Reads the rest of the compound [input] is in. */
    private fun readPositionTags(input: DataInputStream, kind: String, root: Boolean): Pair<Int, Int>? {
        var inLevel: Pair<Int, Int>? = null
        var posX: Int? = null
        var posZ: Int? = null
        var position: IntArray? = null
        while (true) {
            val type = input.readUnsignedByte()
            if (type == 0) break
            val name = readString(input)
            when (type) {
                3 -> {
                    val value = input.readInt()
                    if (name == "xPos") posX = value
                    if (name == "zPos") posZ = value
                }
                11 -> {
                    val len = input.readInt()
                    if (len < 0) throw IOException("negative int array length $len")
                    if (name == "Position" && kind == "entities") {
                        position = IntArray(len) { input.readInt() }
                    } else {
                        input.skipFully(len.toLong() * 4L)
                    }
                }
                10 -> if (root && name == "Level" && kind == "region") {
                    inLevel = readPositionTags(input, kind, root = false)
                } else {
                    skipCompound(input)
                }
                else -> skipPayload(input, type)
            }
        }

        return if (kind == "entities") {
            val p = position ?: return null
            if (p.size != 2) throw IOException("Position has ${p.size} int(s), expected 2")
            p[0] to p[1]
        } else {
            val x = posX ?: return inLevel
            val z = posZ ?: return inLevel
            x to z
        }
    }

    private fun readString(input: DataInputStream): String {
        val len = input.readUnsignedShort()
        val bytes = ByteArray(len)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun skipString(input: DataInputStream) {
        val len = input.readUnsignedShort()
        input.skipFully(len.toLong())
    }

    private fun skipCompound(input: DataInputStream) {
        while (true) {
            val type = input.readUnsignedByte()
            if (type == 0) return
            skipString(input)
            skipPayload(input, type)
        }
    }

    private fun skipPayload(input: DataInputStream, type: Int) {
        when (type) {
            1 -> input.skipFully(1)
            2 -> input.skipFully(2)
            3 -> input.skipFully(4)
            4 -> input.skipFully(8)
            5 -> input.skipFully(4)
            6 -> input.skipFully(8)
            7 -> {
                val len = input.readInt()
                if (len < 0) throw IOException("negative byte array length $len")
                input.skipFully(len.toLong())
            }
            8 -> skipString(input)
            9 -> {
                val elemType = input.readUnsignedByte()
                val len = input.readInt()
                if (len < 0) throw IOException("negative list length $len")
                if (len > 0 && elemType == 0) throw IOException("non-empty list of TAG_End")
                for (i in 0 until len) skipPayload(input, elemType)
            }
            10 -> skipCompound(input)
            11 -> {
                val len = input.readInt()
                if (len < 0) throw IOException("negative int array length $len")
                input.skipFully(len.toLong() * 4L)
            }
            12 -> {
                val len = input.readInt()
                if (len < 0) throw IOException("negative long array length $len")
                input.skipFully(len.toLong() * 8L)
            }
            else -> throw IOException("unknown NBT tag type $type")
        }
    }
}
