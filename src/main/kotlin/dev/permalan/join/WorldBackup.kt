// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object WorldBackup {
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun zip(levelDir: Path, dest: Path): Long {
        AtomicFiles.writeAtomic(dest) { tmp ->
            val files = ArrayList<Path>()
            Files.walk(levelDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { files.add(it) }
            }
            files.sort()
            ZipOutputStream(Files.newOutputStream(tmp)).use { zos ->
                for (file in files) {
                    if (file.fileName.toString() == "session.lock") continue
                    val name = levelDir.relativize(file).joinToString("/") { it.toString() }
                    zos.putNextEntry(ZipEntry(name))
                    Files.newInputStream(file).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        return Files.size(dest)
    }

    fun defaultDest(gameDir: Path, worldName: String, now: LocalDateTime = LocalDateTime.now(), tag: String? = null): Path {
        val safe = worldName
            .map { ch -> if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '.' || ch == '_' || ch == '-') ch else '_' }
            .joinToString("")
            .take(60)
            .ifEmpty { "world" }
        val suffix = if (tag != null) "-$tag" else ""
        return gameDir.resolve("permalan").resolve("backups").resolve("$safe$suffix-${STAMP.format(now)}.zip")
    }
}
