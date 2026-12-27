// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.hopline.compat.compoundOrEmpty
import dev.hopline.compat.stringOr
import dev.permalan.PermaLan
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.compat.LodHome
import dev.permalan.sync.BlobHashMismatchException
import dev.permalan.sync.LocalPackStore
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.PackCache
import dev.permalan.sync.WorldMaterializer
import dev.permalan.util.AtomicFiles
import dev.hopline.util.Json
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo

class WorldDownloader(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val cacheDir: Path,
    /** False for a copy apart from the player's own world: state.json describes that one. */
    private val recordHead: Boolean = true,
    /** Called before anything is written, and may throw. */
    private val beforeWriting: (DiskNeed) -> Unit = {},
    /** Receives the replaced local copy after a successful swap (moved into the backup manager); null = keep it as <levelId>.permalan-old. */
    private val onReplaced: ((Path) -> Unit)? = null,
) {
    private val root = "worlds/$cloudId"
    private val packsPrefix = "$root/packs/"
    private val packsDir = cacheDir.resolve("packs")
    private val stateFile = cacheDir.resolve("state.json")

    private data class PackDownload(val name: String, val remotePath: String, val localFile: Path, val size: Long)
    private data class LocalState(val lastHead: String? = null)

    fun download(headPath: String, targetDir: Path, progress: (doneBytes: Long, totalBytes: Long) -> Unit): Manifest {
        val startedAt = System.currentTimeMillis()
        val manifestBytes = backend.readSmall(headPath)?.bytes
            ?: throw IllegalStateException("Missing head manifest: $headPath")
        val manifest = ManifestJson.fromJson(String(manifestBytes, Charsets.UTF_8))

        val requiredPacks = PackCache.referencedPacks(manifest)
        val remotePacks = if (requiredPacks.isEmpty()) {
            emptyMap()
        } else {
            backend.list(packsPrefix).associateBy { it.path }
        }

        var totalBytes = 0L
        var cachedBytes = 0L
        val missing = ArrayList<PackDownload>()
        for (pack in requiredPacks) {
            val remotePath = "$packsPrefix$pack"
            val remote = remotePacks[remotePath]
                ?: throw IllegalStateException("Missing pack in cloud: $remotePath")
            totalBytes += remote.size
            val localFile = packsDir.resolve(pack)
            if (Files.isRegularFile(localFile) && Files.size(localFile) == remote.size) {
                cachedBytes += remote.size
            } else {
                missing.add(PackDownload(pack, remotePath, localFile, remote.size))
            }
        }

        beforeWriting(DiskNeed(totalBytes - cachedBytes, DiskNeed.folderOf(manifest)))
        Files.createDirectories(packsDir)
        progress(cachedBytes, totalBytes)
        downloadPacks(missing, cachedBytes, totalBytes, progress)

        try {
            materializeAndSwap(manifest, targetDir)
        } catch (e: BlobHashMismatchException) {
            recoverFromCorruptPack(manifest, targetDir, e, remotePacks, cachedBytes, totalBytes, progress)
        }
        if (recordHead) saveState(LocalState(lastHead = headPath))
        PackCache.prune(packsDir, manifest)
        PermaLan.LOG.info(
            "Downloaded world {} ({} bytes) in {} ms",
            headPath.substringAfterLast('/'),
            totalBytes,
            System.currentTimeMillis() - startedAt,
        )
        return manifest
    }

    private fun downloadPacks(
        packs: List<PackDownload>,
        initialDoneBytes: Long,
        totalBytes: Long,
        progress: (doneBytes: Long, totalBytes: Long) -> Unit,
    ) {
        if (packs.isEmpty()) return

        val progressLock = Any()
        var doneBytes = initialDoneBytes
        var streamedBytes = 0L

        val parallelism = backend.downloadParallelism.coerceAtLeast(1)
        val threadCounter = AtomicInteger(1)
        val pool = Executors.newFixedThreadPool(parallelism) { r ->
            Thread(r, "PermaLAN-Download-${threadCounter.getAndIncrement()}").apply { isDaemon = true }
        }
        val futures = ArrayList<Future<Unit>>(packs.size)
        val partial = ArrayList<Path>()
        try {
            val ecs = ExecutorCompletionService<Unit>(pool)
            for (pack in packs) {
                if (backend.readsParts && pack.size > 2 * PART_BYTES) {
                    val tmp = packsDir.resolve(".tmp-${pack.name}-${UUID.randomUUID()}").also(partial::add)
                    val starts = (0 until pack.size step PART_BYTES).toList()
                    val left = AtomicInteger(starts.size)
                    for (from in starts) {
                        futures.add(
                            ecs.submit(
                                Callable {
                                    val length = minOf(PART_BYTES, pack.size - from).toInt()
                                    val bytes = backend.readRange(pack.remotePath, from, length)
                                    if (bytes.size != length) throw IOException("${pack.name}: ${bytes.size} of $length bytes at $from")
                                    FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { file ->
                                        val buffer = ByteBuffer.wrap(bytes)
                                        while (buffer.hasRemaining()) file.write(buffer, from + buffer.position())
                                    }
                                    if (left.decrementAndGet() == 0) moveReplacing(tmp, pack.localFile)
                                    synchronized(progressLock) {
                                        doneBytes += length
                                        progress((doneBytes + streamedBytes).coerceIn(0L, totalBytes), totalBytes)
                                    }
                                },
                            ),
                        )
                    }
                    continue
                }
                futures.add(
                    ecs.submit(
                        Callable {
                            if (Thread.currentThread().isInterrupted) {
                                throw InterruptedException("Download cancelled")
                            }
                            val tmp = packsDir.resolve(".tmp-${pack.name}-${UUID.randomUUID()}")
                            var packStreamed = 0L
                            var completed = false
                            try {
                                backend.download(pack.remotePath, tmp) { delta ->
                                    synchronized(progressLock) {
                                        packStreamed += delta
                                        streamedBytes += delta
                                        progress((doneBytes + streamedBytes).coerceIn(0L, totalBytes), totalBytes)
                                    }
                                }
                                moveReplacing(tmp, pack.localFile)
                                synchronized(progressLock) {
                                    // Count the finished pack exactly, whatever its backend reported.
                                    streamedBytes -= packStreamed
                                    doneBytes += pack.size
                                    completed = true
                                    progress((doneBytes + streamedBytes).coerceIn(0L, totalBytes), totalBytes)
                                }
                            } finally {
                                Files.deleteIfExists(tmp)
                                if (!completed) {
                                    synchronized(progressLock) { streamedBytes -= packStreamed }
                                }
                            }
                        },
                    ),
                )
            }
            repeat(futures.size) {
                try {
                    ecs.take().get()
                } catch (e: ExecutionException) {
                    futures.forEach { it.cancel(true) }
                    val cause = e.cause
                    if (cause is Throwable) throw cause
                    throw e
                }
            }
        } finally {
            futures.forEach { it.cancel(true) }
            pool.shutdownNow()
            if (partial.isNotEmpty()) {
                pool.awaitTermination(10, TimeUnit.SECONDS)
                for (tmp in partial) runCatching { Files.deleteIfExists(tmp) }
            }
        }
    }

    /**
     * A pack failed its per-item hash check during materialization. The local copy is corrupt
     * (its size can still match the remote, so the size check alone cannot catch it), so delete
     * it from the local pack cache, re-download it and retry materialization exactly once.
     * The swap into targetDir only happens after a successful materialization, so the previous
     * world is never touched, neither by the failed attempt nor by the retry.
     */
    private fun recoverFromCorruptPack(
        manifest: Manifest,
        targetDir: Path,
        firstFailure: BlobHashMismatchException,
        remotePacks: Map<String, RemoteFile>,
        cachedBytes: Long,
        totalBytes: Long,
        progress: (doneBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val pack = firstFailure.pack
        val remotePath = "$packsPrefix$pack"
        val remote = remotePacks[remotePath]
            ?: throw IOException(
                "Corrupt cached pack $pack cannot be re-fetched: missing in cloud at $remotePath",
                firstFailure,
            )
        PermaLan.LOG.warn("Cached pack {} failed its hash check; deleting it and re-downloading", pack)
        val localFile = packsDir.resolve(pack)
        Files.deleteIfExists(localFile)
        downloadPacks(
            listOf(PackDownload(pack, remotePath, localFile, remote.size)),
            initialDoneBytes = 0L,
            totalBytes = remote.size,
        ) { done, _ ->
            progress((cachedBytes - remote.size + done).coerceIn(0L, totalBytes), totalBytes)
        }
        try {
            materializeAndSwap(manifest, targetDir)
        } catch (retry: BlobHashMismatchException) {
            throw IOException(
                "World pack ${retry.pack} is still corrupt after re-downloading it; " +
                    "join aborted and the previous world was left untouched",
                retry,
            )
        }
    }

    private fun materializeAndSwap(manifest: Manifest, targetDir: Path) {
        val normalizedTarget = targetDir.toAbsolutePath().normalize()
        val parent = normalizedTarget.parent
            ?: throw IllegalArgumentException("Target directory must have a parent: $targetDir")
        Files.createDirectories(parent)

        val tempDir = Files.createTempDirectory(parent, ".${normalizedTarget.fileName}-tmp-")
        try {
            WorldMaterializer.materialize(manifest, tempDir, LocalPackStore(packsDir))

            val oldDir = parent.resolve("${normalizedTarget.fileName}.permalan-old")
            val hadTarget = Files.exists(normalizedTarget)
            if (hadTarget) {
                AtomicFiles.deleteRecursively(oldDir)
                AtomicFiles.moveFolder(normalizedTarget, oldDir)
            }

            try {
                AtomicFiles.moveFolder(tempDir, normalizedTarget)
            } catch (e: Exception) {
                if (hadTarget && Files.exists(oldDir) && !Files.exists(normalizedTarget)) {
                    try {
                        AtomicFiles.moveFolder(oldDir, normalizedTarget)
                    } catch (restoreError: Exception) {
                        e.addSuppressed(restoreError)
                    }
                }
                throw e
            }

            if (hadTarget && Files.exists(oldDir)) {
                LodHome.gather(oldDir, cacheDir.resolve(LodHome.FOLDER))
                val adopt = onReplaced
                if (adopt != null) {
                    try {
                        adopt(oldDir)
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Could not move the replaced world into backups; kept as {}: {}", oldDir.fileName, e.toString())
                        renameBackupDisplayName(oldDir)
                    }
                } else {
                    renameBackupDisplayName(oldDir)
                }
            }
        } finally {
            AtomicFiles.deleteRecursively(tempDir)
        }
    }

    private fun renameBackupDisplayName(oldDir: Path) {
        try {
            val levelDat = oldDir.resolve("level.dat")
            if (!Files.isRegularFile(levelDat)) return
            val root = dev.hopline.compat.readNbtFile(levelDat)
            val data = root.compoundOrEmpty("Data")
            val name = data.stringOr("LevelName", "")
            if (!name.endsWith(" (copia anterior)")) {
                data.putString("LevelName", "$name (copia anterior)")
                root.put("Data", data)
                dev.hopline.compat.writeNbtFile(root, levelDat)
            }
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Could not rename backup world display name: {}", e.toString())
        }
    }

    private fun saveState(state: LocalState) {
        Files.createDirectories(cacheDir)
        val tmp = stateFile.resolveSibling("${stateFile.fileName}.tmp")
        try {
            Files.writeString(tmp, gson.toJson(state), Charsets.UTF_8)
            moveReplacing(tmp, stateFile)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun moveReplacing(source: Path, target: Path) {
        AtomicFiles.replace(source, target)
    }

    companion object {
        private val gson = Json.withNulls
        private const val PART_BYTES = 8L shl 20
    }
}
