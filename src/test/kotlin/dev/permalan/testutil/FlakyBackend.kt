// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.testutil

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class FlakyBackend(val delegate: StorageBackend) : StorageBackend {

    enum class Op { READ_SMALL, WRITE_IF_MATCH, UPLOAD, READ_RANGE, DOWNLOAD, LIST, DELETE, QUOTA }

    @Volatile var failUploadsMatching: (String) -> Boolean = { false }
    @Volatile var failWriteIfMatchMatching: (String) -> Boolean = { false }
    /** Written, but whoever wrote it only sees an error. */
    @Volatile var loseAnswersMatching: (String) -> Boolean = { false }
    @Volatile var truncateDownloads: (String) -> Boolean = { false }
    @Volatile var corruptDownloads: (String) -> Boolean = { false }
    @Volatile var uploadDelayMillis: Long = 0L
    @Volatile var uploadException: (String) -> Exception? = { null }

    private val counts = ConcurrentHashMap<Op, AtomicInteger>()
    private val failNth = ConcurrentHashMap<Op, MutableSet<Int>>()

    fun failNthCall(op: Op, n: Int) {
        failNth.computeIfAbsent(op) { ConcurrentHashMap.newKeySet() }.add(n)
    }

    fun counter(op: Op): Int = counts[op]?.get() ?: 0

    fun clearFaults() {
        failUploadsMatching = { false }
        failWriteIfMatchMatching = { false }
        loseAnswersMatching = { false }
        truncateDownloads = { false }
        corruptDownloads = { false }
        uploadDelayMillis = 0L
        uploadException = { null }
        failNth.clear()
    }

    private fun tally(op: Op, path: String) {
        val counter = counts.computeIfAbsent(op) { AtomicInteger() }
        val call = counter.incrementAndGet()
        if (failNth[op]?.contains(call) == true) {
            throw IOException("injected: $op call #$call for $path")
        }
    }

    override val id: String
        get() = delegate.id

    override fun readSmall(path: String): Versioned? {
        tally(Op.READ_SMALL, path)
        return delegate.readSmall(path)
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        tally(Op.WRITE_IF_MATCH, path)
        if (failWriteIfMatchMatching(path)) throw IOException("injected writeIfMatch: $path")
        val result = delegate.writeIfMatch(path, bytes, expectedEtag)
        if (loseAnswersMatching(path)) throw IOException("injected lost answer: $path")
        return result
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        tally(Op.UPLOAD, path)
        if (failUploadsMatching(path)) throw IOException("injected upload: $path")
        if (uploadDelayMillis > 0) Thread.sleep(uploadDelayMillis)
        uploadException(path)?.let { throw it }
        delegate.upload(path, file, progress)
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        tally(Op.READ_RANGE, path)
        val bytes = delegate.readRange(path, offset, length)
        if (corruptDownloads(path)) return flipByte(bytes)
        if (truncateDownloads(path)) return bytes.copyOf(bytes.size / 2)
        return bytes
    }

    override fun download(path: String, target: Path) {
        tally(Op.DOWNLOAD, path)
        delegate.download(path, target)
        if (corruptDownloads(path)) {
            if (!Files.isRegularFile(target)) return
            val bytes = Files.readAllBytes(target)
            if (bytes.isEmpty()) return
            flipByte(bytes)
            Files.write(target, bytes)
        } else if (truncateDownloads(path)) {
            if (!Files.isRegularFile(target)) return
            val size = Files.size(target)
            if (size <= 0L) return
            FileChannel.open(target, StandardOpenOption.WRITE).use { it.truncate(size / 2) }
        }
    }

    override fun list(prefix: String): List<RemoteFile> {
        tally(Op.LIST, prefix)
        return delegate.list(prefix)
    }

    override fun listQuick(prefix: String): List<RemoteFile> {
        tally(Op.LIST, prefix)
        return delegate.listQuick(prefix)
    }

    override fun delete(path: String) {
        tally(Op.DELETE, path)
        delegate.delete(path)
    }

    override fun quota(): Quota {
        tally(Op.QUOTA, "")
        return delegate.quota()
    }

    override fun serverTimeMillis(): Long = delegate.serverTimeMillis()

    override val maxBlobBytes: Long get() = delegate.maxBlobBytes

    override val uploadParallelism: Int get() = delegate.uploadParallelism

    private fun flipByte(bytes: ByteArray): ByteArray {
        if (bytes.isNotEmpty()) {
            val idx = bytes.size / 2
            bytes[idx] = (bytes[idx].toInt() xor 0xFF).toByte()
        }
        return bytes
    }
}
