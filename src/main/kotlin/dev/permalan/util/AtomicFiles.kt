// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator
import kotlin.io.path.writeText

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
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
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
        writeAtomic(target) { tmp -> tmp.writeText(text) }

    /** Deletes [root] and everything under it, deepest entries first. Does nothing if [root] does not exist. */
    fun deleteRecursively(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}
