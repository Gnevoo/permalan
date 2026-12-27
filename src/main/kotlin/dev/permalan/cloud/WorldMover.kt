// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import com.google.gson.JsonParseException
import dev.permalan.PermaLan
import dev.hopline.util.Json
import java.io.IOException
import java.nio.file.Files

/**
 * Where a world went after it was moved to another main cloud. Written as
 * `worlds/<cloudId>/moved.json` in the old cloud, so old invites and old bindings still find it.
 */
data class MovedTo(
    val provider: String,
    val appKey: String,
    val refreshToken: String,
    val label: String,
    val movedAtMillis: Long,
) {
    /** Never prints the credentials. */
    override fun toString(): String = "MovedTo(provider=$provider, label=$label, movedAtMillis=$movedAtMillis, appKey=***, refreshToken=***)"

    companion object {
        fun path(cloudId: String): String = "worlds/$cloudId/moved.json"

        fun parse(bytes: ByteArray): MovedTo {
            val raw = try {
                Json.compact.fromJson(String(bytes, Charsets.UTF_8), MovedTo::class.java)
            } catch (e: JsonParseException) {
                throw IllegalArgumentException("moved.json is not valid JSON", e)
            } ?: throw IllegalArgumentException("moved.json is empty")
            @Suppress("SENSELESS_COMPARISON")
            require(raw.provider != null && raw.appKey != null && raw.refreshToken != null) { "moved.json is incomplete" }
            @Suppress("SENSELESS_COMPARISON")
            return if (raw.label == null) raw.copy(label = raw.provider) else raw
        }

        fun encode(moved: MovedTo): ByteArray = Json.compact.toJson(moved).toByteArray(Charsets.UTF_8)

        /** The redirect left in [main] for world [cloudId]; null when the world was never moved. */
        fun read(main: StorageBackend, cloudId: String): MovedTo? =
            main.readSmall(path(cloudId))?.let { parse(it.bytes) }
    }
}

/**
 * Copies a world from one main cloud to another.
 *
 * The caller must hold the world's lease in [from] (so nobody uploads meanwhile) and pass the raw
 * main backends, not a [StripedBackend]: packs living on the world's volumes stay where they are
 * and `volumes.json` travels with the world, so they keep being found.
 */
object WorldMover {
    /** Files that only matter to the cloud they are in: the lease, the redirect, P2P and handoff signaling. */
    private val SKIPPED = listOf("lease.json", "moved.json", "p2p/", "handoff/")

    /**
     * Copies every file of world [cloudId] from [from] to [to], checking each copy, then writes the
     * redirect [target] into [from]. Files already in [to] with the same size are not copied again,
     * so an interrupted move can simply be run again. Nothing is deleted from [from].
     */
    fun move(
        from: StorageBackend,
        to: StorageBackend,
        cloudId: String,
        target: MovedTo,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val root = "worlds/$cloudId/"
        val files = from.list(root).filter { f ->
            f.path.startsWith(root) && SKIPPED.none { f.path.removePrefix(root).startsWith(it) }
        }
        val already = to.list(root).associateBy { it.path }
        progress(0, files.size)
        for ((index, file) in files.withIndex()) {
            val existing = already[file.path]
            // Packs and manifests never change, so a copy of the same size is the same file. Small
            // mutable files (head, settings…) are always copied again.
            val immutable = file.path.startsWith("${root}packs/") || file.path.startsWith("${root}manifests/")
            if (!(immutable && existing != null && existing.size == file.size)) copyOne(from, to, file)
            progress(index + 1, files.size)
        }
        when (val r = from.writeIfMatch(MovedTo.path(cloudId), MovedTo.encode(target), from.readSmall(MovedTo.path(cloudId))?.etag)) {
            is CasResult.Ok -> PermaLan.LOG.info("World {} moved to {} ({} files)", cloudId, target.label, files.size)
            is CasResult.Conflict -> throw IOException("moved.json changed while the world was being moved")
        }
    }

    private fun copyOne(from: StorageBackend, to: StorageBackend, file: RemoteFile) {
        val tmp = Files.createTempFile("permalan-move-", ".bin")
        try {
            from.download(file.path, tmp)
            val size = Files.size(tmp)
            if (size != file.size) throw IOException("Moving ${file.path}: got $size bytes, expected ${file.size}")
            to.upload(file.path, tmp) {}
            if (size > 0) {
                val last = to.readRange(file.path, size - 1, 1)
                val expected = java.io.RandomAccessFile(tmp.toFile(), "r").use { it.seek(size - 1); it.readByte() }
                if (last.size != 1 || last[0] != expected) throw IOException("Moving ${file.path}: the copy could not be verified")
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
