// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

object UnsyncedGuard {
    /** True when some file in worldDir (recursive, ignoring "session.lock") was modified more than toleranceMs after stateFile. False if worldDir or stateFile doesn't exist. */
    fun hasUnsyncedChanges(worldDir: Path, stateFile: Path, toleranceMs: Long = 2000): Boolean {
        if (!Files.isDirectory(worldDir) || !Files.isRegularFile(stateFile)) return false
        val stateMtime = Files.getLastModifiedTime(stateFile).toMillis()
        var newer = false
        Files.walk(worldDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString() != "session.lock" }
                .forEach { file ->
                    if (Files.getLastModifiedTime(file).toMillis() > stateMtime + toleranceMs) {
                        newer = true
                    }
                }
        }
        return newer
    }

    /** Zips worldDir with WorldBackup.zip into <gameDir>/permalan/backups, tagged "-sin-subir", and prunes old ones. Returns the zip path. */
    fun backupUnsynced(gameDir: Path, worldName: String, worldDir: Path, keep: Int = 5): Path {
        val dest = WorldBackup.defaultDest(gameDir, worldName, tag = "sin-subir")
        WorldBackup.zip(worldDir, dest)
        val dir = dest.toAbsolutePath().parent
        val prefix = dest.fileName.toString().replace(Regex("-\\d{8}-\\d{6}\\.zip$"), "") + "-"
        val matching = Files.list(dir).use { stream ->
            stream.filter { p ->
                val name = p.fileName.toString()
                Files.isRegularFile(p) && name.startsWith(prefix) && name.endsWith(".zip")
            }.collect(Collectors.toList())
        }.sortedByDescending { Files.getLastModifiedTime(it).toMillis() }
        for (old in matching.drop(keep)) {
            Files.deleteIfExists(old)
        }
        return dest
    }
}
