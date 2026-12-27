// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator

/** File helpers shared by the stores and caches that must never leave a half-written file behind. */
object AtomicFiles {
    /** The sibling temp file used by [writeAtomic]: the target name plus ".tmp". */
    fun tempFor(target: Path): Path = target.resolveSibling("${target.fileName}.tmp")

    /**
     * Writes [target] through a sibling "<name>.tmp" file filled by [write], then moves it into place
     * (atomically when the file system allows it). Parent folders are created. If anything fails the
     * temp file is deleted and the exception is rethrown.
     */
    fun writeAtomic(target: Path, write: (tmp: Path) -> Unit) {
        target.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val tmp = tempFor(target)
        try {
            write(tmp)
            replace(tmp, target)
        } catch (t: Throwable) {
            try {
                Files.deleteIfExists(tmp)
            } catch (cleanup: Exception) {
                t.addSuppressed(cleanup)
            }
            throw t
        }
    }

    fun writeAtomic(target: Path, bytes: ByteArray) = writeAtomic(target) { tmp -> Files.write(tmp, bytes) }

    /** Writes [text] as UTF-8. */
    fun writeAtomic(target: Path, text: String) =
        writeAtomic(target) { tmp -> Files.writeString(tmp, text, StandardCharsets.UTF_8) }

    /** Puts a finished file into its place. On Windows another program that reads one of them can be in the way for a moment. */
    fun replace(source: Path, target: Path, patienceMillis: Long = 3_000) {
        val end = System.nanoTime() + patienceMillis * 1_000_000
        while (true) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
                }
                return
            } catch (e: java.nio.file.AccessDeniedException) {
                // A folder in its place, or no permission at all, does not go away by waiting.
                if (System.nanoTime() > end || !WINDOWS || Files.isDirectory(target)) throw e
                Thread.sleep(20)
            }
        }
    }

    private val WINDOWS = java.io.File.separatorChar == '\\'

    /**
     * Moves a folder. On Windows that fails for as long as any program looks into it, and an antivirus does with files
     * that have just been written.
     */
    fun moveFolder(source: Path, target: Path, patienceMillis: Long = 15_000) {
        val end = System.nanoTime() + patienceMillis * 1_000_000
        while (true) {
            try {
                Files.move(source, target)
                return
            } catch (e: java.nio.file.FileSystemException) {
                if (e is java.nio.file.FileAlreadyExistsException || e is java.nio.file.NoSuchFileException || System.nanoTime() > end) throw e
                Thread.sleep(100)
            }
        }
    }

    /** Bytes of all files under [root]: 0 when it does not exist, and also when it cannot be read. */
    fun sizeOf(root: Path): Long = try {
        Files.walk(root).use { s -> s.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum() }
    } catch (_: java.io.IOException) {
        0L
    } catch (_: java.io.UncheckedIOException) {
        0L
    }

    /** Deletes [root] and everything under it, deepest entries first. Does nothing if [root] does not exist. */
    fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}
