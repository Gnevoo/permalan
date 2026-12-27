// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.hopline.util.Hashing
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class LocalFolderBackend(
    root: Path,
    private val totalBytes: Long = 5L shl 30,
    private val clock: () -> Long = System::currentTimeMillis,
) : StorageBackend {

    private val root: Path = root.toAbsolutePath().normalize()
    private val lock: Any = locks.computeIfAbsent(this.root) { Any() }

    init {
        Files.createDirectories(this.root)
    }

    override val id: String
        get() = "local"

    override fun readSmall(path: String): Versioned? {
        val file = resolve(path)
        if (!Files.isRegularFile(file)) return null
        val bytes = Files.readAllBytes(file)
        return Versioned(bytes, Hashing.sha256Hex(bytes))
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        val target = resolve(path)
        synchronized(lock) {
            val currentEtag = if (Files.isRegularFile(target)) Hashing.sha256Hex(Files.readAllBytes(target)) else null
            if (currentEtag != expectedEtag) return CasResult.Conflict(currentEtag)
            Files.createDirectories(target.parent)
            val tmp = target.parent.resolve(TMP_PREFIX + UUID.randomUUID())
            try {
                Files.write(tmp, bytes)
                moveAtomic(tmp, target)
            } finally {
                Files.deleteIfExists(tmp)
            }
            return CasResult.Ok(Hashing.sha256Hex(bytes))
        }
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val target = resolve(path)
        val total = Files.size(file)
        synchronized(lock) {
            Files.createDirectories(target.parent)
            val tmp = target.parent.resolve(TMP_PREFIX + UUID.randomUUID())
            try {
                Files.copy(file, tmp, StandardCopyOption.REPLACE_EXISTING)
                moveAtomic(tmp, target)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        progress(total)
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        val file = resolve(path)
        FileChannel.open(file, StandardOpenOption.READ).use { ch ->
            val size = ch.size()
            if (length <= 0 || offset >= size) return ByteArray(0)
            val start = offset.coerceAtLeast(0L)
            val len = minOf(length.toLong(), size - start).toInt()
            val buf = ByteBuffer.allocate(len)
            ch.position(start)
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) break
            }
            val out = ByteArray(buf.position())
            buf.flip()
            buf.get(out)
            return out
        }
    }

    override fun download(path: String, target: Path) {
        download(path, target, onBytes = {})
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        val source = resolve(path)
        target.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        Files.newInputStream(source).use { input -> copyReporting(input, target, onBytes) }
    }

    // Walks run under the write lock: a concurrent write renames its temp file mid-walk otherwise.
    override fun list(prefix: String): List<RemoteFile> = synchronized(lock) { listLocked(prefix) }

    private fun listLocked(prefix: String): List<RemoteFile> {
        if (!Files.exists(root)) return emptyList()
        val out = ArrayList<RemoteFile>()
        Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { f ->
                if (f.fileName.toString().startsWith(TMP_PREFIX)) return@forEach
                val rel = root.relativize(f).joinToString("/") { it.toString() }
                if (rel.startsWith(prefix)) {
                    val bytes = Files.readAllBytes(f)
                    out.add(RemoteFile(rel, bytes.size.toLong(), Hashing.sha256Hex(bytes)))
                }
            }
        }
        out.sortBy { it.path }
        return out
    }

    override fun delete(path: String) {
        synchronized(lock) {
            Files.deleteIfExists(resolve(path))
        }
    }

    override fun quota(): Quota = synchronized(lock) { quotaLocked() }

    private fun quotaLocked(): Quota {
        var used = 0L
        if (Files.exists(root)) {
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { f ->
                    if (!f.fileName.toString().startsWith(TMP_PREFIX)) {
                        used += Files.size(f)
                    }
                }
            }
        }
        return Quota(totalBytes, used)
    }

    override fun serverTimeMillis(): Long = clock()

    private fun resolve(path: String): Path {
        val p = root.resolve(path).normalize()
        require(p.startsWith(root)) { "path escapes root: $path" }
        return p
    }

    private fun moveAtomic(tmp: Path, target: Path) {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val TMP_PREFIX = ".tmp-"
        private val locks = ConcurrentHashMap<Path, Any>()
    }
}
