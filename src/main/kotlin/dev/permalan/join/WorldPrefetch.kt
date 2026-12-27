// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.PackCache
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CancellationException

/**
 * Brings the packs of a world to this PC's cache ahead of time, one after another and slowly. [WorldDownloader] then
 * finds them there. The local copy of the world itself is not touched.
 */
class WorldPrefetch(
    private val backend: StorageBackend,
    cloudId: String,
    cacheDir: Path,
    private val bytesPerSecond: Long,
    private val isCancelled: () -> Boolean,
) {
    private val packsPrefix = "worlds/$cloudId/packs/"
    private val packsDir = cacheDir.resolve("packs")

    /** Downloads what the copy [head] needs and is not here. Returns the bytes downloaded. */
    fun run(head: String): Long {
        val bytes = backend.readSmall(head)?.bytes ?: throw IOException("Missing head manifest: $head")
        val manifest = ManifestJson.fromJson(String(bytes, Charsets.UTF_8))
        val needed = PackCache.referencedPacks(manifest)
        Files.createDirectories(packsDir)
        deleteLeftovers()

        val here = needed.filter { Files.isRegularFile(packsDir.resolve(it)) }
        var downloaded = 0L
        // Packs never change once written, so those that are here need no look at the cloud. A broken one is found
        // by its size or its hashes when the world is put together.
        if (here.size < needed.size) {
            val sizes = backend.list(packsPrefix).associate { it.path to it.size }
            val missing = (needed - here.toSet()).map { name ->
                name to (sizes[packsPrefix + name] ?: throw IOException("Missing pack in cloud: $name"))
            }
            val total = missing.sumOf { it.second }
            // The world is put together next to the packs later, so it needs its place too.
            val free = Files.getFileStore(packsDir).usableSpace
            if (free < total * 2 + KEEP_FREE_BYTES) throw IOException("Not enough free disk space for $total bytes")
            val pace = Pace(bytesPerSecond, isCancelled)
            for ((name, size) in missing) {
                checkCancelled()
                download(name, pace)
                downloaded += size
            }
        }
        checkCancelled()
        PackCache.prune(packsDir, manifest)
        return downloaded
    }

    private fun download(name: String, pace: Pace) {
        val tmp = packsDir.resolve("$TEMP_PREFIX$name-${UUID.randomUUID()}")
        try {
            backend.download(packsPrefix + name, tmp) { pace.took(it) }
            val target = packsDir.resolve(name)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** Of a game that was closed in the middle of a download. */
    private fun deleteLeftovers() {
        val old = System.currentTimeMillis() - LEFTOVER_MILLIS
        Files.newDirectoryStream(packsDir, "$TEMP_PREFIX*").use { files ->
            for (file in files) {
                try {
                    if (Files.getLastModifiedTime(file).toMillis() < old) Files.deleteIfExists(file)
                } catch (e: IOException) {
                    PermaLan.LOG.warn("Could not delete {}: {}", file.fileName, e.toString())
                }
            }
        }
    }

    private fun checkCancelled() {
        if (isCancelled()) throw CancellationException("Cancelled")
    }

    /** Holds the download back to [bytesPerSecond]. Some clouds report from several threads: all of them share it. */
    internal class Pace(private val bytesPerSecond: Long, private val isCancelled: () -> Boolean) {
        private var freeAt = System.nanoTime()

        fun took(bytes: Long) {
            val until = synchronized(this) {
                freeAt = maxOf(freeAt, System.nanoTime()) + bytes * 1_000_000_000L / bytesPerSecond
                freeAt
            }
            while (true) {
                if (isCancelled()) throw CancellationException("Cancelled")
                val millis = (until - System.nanoTime()) / 1_000_000L
                if (millis <= 0L) return
                Thread.sleep(minOf(millis, 200L))
            }
        }
    }

    private companion object {
        const val TEMP_PREFIX = ".tmp-"
        const val KEEP_FREE_BYTES = 1L shl 30
        const val LEFTOVER_MILLIS = 24L * 60L * 60L * 1000L
    }
}
