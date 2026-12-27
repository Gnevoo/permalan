// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The `gboxes` account-key convention and world provisioning.
 *
 * A `gboxes` account's `appKey` identifies the world's index file on Drive, prefixed so the invite
 * never carries the creator key: the creator's account is `c:<indexId>`, every invited friend's is
 * `m:<indexId>`. Each player authenticates with their OWN Google refresh token.
 */
object BoxWorld {
    const val PROVIDER = "gboxes"

    fun creatorKey(indexId: String): String = "c:$indexId"

    fun memberKey(indexId: String): String = "m:$indexId"

    /** Strips the `c:` / `m:` prefix; anything else is an [IllegalArgumentException]. */
    fun indexIdOf(appKey: String): String = when {
        appKey.startsWith("c:") -> appKey.removePrefix("c:")
        appKey.startsWith("m:") -> appKey.removePrefix("m:")
        else -> throw IllegalArgumentException("gboxes: bad account key (expected c:/m: prefix)")
    }

    fun isCreatorKey(appKey: String): Boolean = appKey.startsWith("c:")

    /**
     * Creates a fresh share in Drive: the folder, the `dir` directory box, [pool] empty boxes and the
     * link-shared `index`. Returns the index file id. Calls [progress] after each box created.
     */
    fun create(
        files: BoxFiles,
        worldName: String,
        pool: Int = BoxedDriveBackend.POOL_SIZE,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): String {
        val folder = files.createFolder("PermaLAN - " + worldName.take(60))
        val dir = files.createFile(folder, "dir", """{"v":1,"files":{}}""".toByteArray())
        val boxes = ArrayList<String>(pool)
        for (i in 0 until pool) {
            boxes.add(files.createFile(folder, "box-%03d".format(i), ByteArray(0)))
            progress(i + 1, pool)
        }
        val index = BoxIndex(1, folder, dir, boxes)
        val indexId = files.createFile(folder, "index", BoxIndex.toJson(index).toByteArray())
        files.setAnyoneReader(indexId)
        return indexId
    }

    private val cache = ConcurrentHashMap<String, BoxIndex>()

    /**
     * Loads the index: the creator reads it with its own token ([BoxFiles.read]); members fetch it
     * anonymously ([BoxIndex.fetchPublic]) because they have no grant on it yet. Successful loads are
     * cached per index id: the index is immutable (boxes are fixed at creation).
     */
    fun loadIndex(files: BoxFiles, appKey: String): BoxIndex {
        val indexId = indexIdOf(appKey)
        cache[indexId]?.let { return it }
        val index = if (isCreatorKey(appKey)) {
            val read = files.read(indexId) ?: throw IOException("gboxes: index file missing ($indexId)")
            BoxIndex.parse(String(read.first, Charsets.UTF_8))
        } else {
            BoxIndex.fetchPublic(indexId)
        }
        cache[indexId] = index
        return index
    }
}
