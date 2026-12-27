// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

data class RemoteFile(val path: String, val size: Long, val etag: String)

data class Quota(val totalBytes: Long, val usedBytes: Long) {
    val freeBytes get() = totalBytes - usedBytes
}

data class Versioned(val bytes: ByteArray, val etag: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Versioned) return false
        return etag == other.etag && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + etag.hashCode()
}

/**
 * Copies [input] into [target] in 64 KiB chunks, calling [onBytes] with each chunk's length as it is written.
 */
internal fun copyReporting(input: java.io.InputStream, target: java.nio.file.Path, onBytes: (Long) -> Unit) {
    java.nio.file.Files.newOutputStream(
        target,
        java.nio.file.StandardOpenOption.CREATE,
        java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
        java.nio.file.StandardOpenOption.WRITE,
    ).use { out ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            out.write(buffer, 0, n)
            onBytes(n.toLong())
        }
    }
}

sealed class CasResult {
    data class Ok(val etag: String) : CasResult()
    data class Conflict(val currentEtag: String?) : CasResult()   // currentEtag null = file absent
}

interface StorageBackend {
    val id: String
    fun readSmall(path: String): Versioned?                          // null if absent

    /** expectedEtag == null means "create only if the file does not exist". */
    fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult
    fun upload(path: String, file: java.nio.file.Path, progress: (Long) -> Unit = {})   // unconditional, for immutable blobs
    fun readRange(path: String, offset: Long, length: Int): ByteArray
    fun download(path: String, target: java.nio.file.Path)
    /**
     * Like [download], reporting bytes as they arrive: [onBytes] receives each newly received byte count (a delta), possibly
     * from several threads. The default reports the whole file once at the end.
     */
    fun download(path: String, target: java.nio.file.Path, onBytes: (Long) -> Unit) {
        download(path, target)
        onBytes(java.nio.file.Files.size(target))
    }
    fun list(prefix: String): List<RemoteFile>
    /** Faster listing used by tight polling loops; backends with a direct API override this. */
    fun listQuick(prefix: String): List<RemoteFile> = list(prefix)
    fun delete(path: String)                                         // no error if absent
    fun quota(): Quota

    /** Best estimate of the storage server's clock (epoch ms); local backends return System.currentTimeMillis(). */
    fun serverTimeMillis(): Long

    /** Largest single blob this backend handles well; snapshot packs are cut to this size. */
    val maxBlobBytes: Long get() = 64L shl 20

    /** How many pack uploads may run at the same time. */
    val uploadParallelism: Int get() = 1

    /** How many packs may be downloaded at the same time. */
    val downloadParallelism: Int get() = uploadParallelism

    /** [readRange] only fetches what it is asked for, so a big pack can come in several parts at the same time. */
    val readsParts: Boolean get() = false
}
