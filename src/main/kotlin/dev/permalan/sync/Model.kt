// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import com.google.gson.Gson
import dev.hopline.util.Json

/** Highest manifest `formatVersion` this build can materialize (2 = ItemRef.enc/contentHash). */
const val SUPPORTED_FORMAT_VERSION = 2

/** A manifest was written by a newer PermaLAN than this build understands. */
class UnsupportedWorldFormatException(val formatVersion: Int) :
    IllegalStateException("Unsupported world format version $formatVersion (this build supports up to $SUPPORTED_FORMAT_VERSION)")

/**
 * Reference to a blob stored in a pack.
 *
 * - [enc] == null: the stored bytes are the plain content (formatVersion 1).
 * - [enc] == "deflate": the stored bytes are raw-deflate compressed content; [hash] is still the
 *   sha256 of the STORED bytes (verified by [BlobSource]), [contentHash] is the sha256 of the
 *   uncompressed content used for change detection.
 */
data class ItemRef(
    val pack: String,
    val offset: Long,
    val length: Int,
    val hash: String,
    val enc: String? = null,
    val contentHash: String? = null,
)

data class ChunkRef(
    val timestamp: Int,
    val compressionType: Int,
    val external: Boolean,
    val ref: ItemRef,
)

data class RegionManifest(val chunks: Map<Int, ChunkRef>)

data class Manifest(
    val formatVersion: Int = 1,
    val generation: Long,
    val parentGeneration: Long?,
    val createdAtMillis: Long,
    val files: Map<String, ItemRef>,
    val regions: Map<String, RegionManifest>,
)

object ManifestJson {
    private val gson: Gson = Json.compact

    fun toJson(m: Manifest): String = gson.toJson(m)

    fun fromJson(s: String): Manifest = gson.fromJson(s, Manifest::class.java)
}
