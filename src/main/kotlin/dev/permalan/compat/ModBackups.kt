// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path
import net.minecraft.server.MinecraftServer

/**
 * SimpleBackups (All the Mods and many others) keeps in the world when it made the last backup, but the backups stay on
 * the computer that made them. After a time on another one, the next backup would only have what changed since a backup
 * that is not here and could not be restored. So when others have made one, the next one here is a full one.
 */
object ModBackups {
    private const val DATA = "de.melanx.simplebackups.BackupData"
    private const val RECORD = "simplebackups"

    /** Earlier than any backup, also when the mod is set to count in ticks. */
    private const val NEVER = -1_000_000_000_000L

    private class Session(val server: MinecraftServer, val levelId: String, val record: Path)

    private var session: Session? = null

    /** Server thread: this computer hosts the world now. */
    fun opened(server: MinecraftServer, levelId: String, cacheDir: Path) = guarded {
        val s = Session(server, levelId, cacheDir.resolve(RECORD))
        session = s
        val now = state(s) ?: return@guarded
        val before = if (Files.isRegularFile(s.record)) Files.readString(s.record) else null
        if (!needsFull(before, now)) return@guarded
        val data = data(server) ?: return@guarded
        data.javaClass.getMethod("updateFullBackupTime", Long::class.javaPrimitiveType).invoke(data, NEVER)
        PermaLan.LOG.info("SimpleBackups: the last backup is not on this computer, the next one will be complete")
    }

    /** Server thread, before the last save. */
    fun closing(server: MinecraftServer) = guarded {
        val s = session?.takeIf { it.server === server } ?: return@guarded
        session = null
        state(s)?.let { AtomicFiles.writeAtomic(s.record, it) }
    }

    /** [before]: what this computer wrote down when it last closed the world, null if it never did. */
    internal fun needsFull(before: String?, now: String): Boolean = before != now && !now.endsWith(" 0 0")

    private fun state(s: Session): String? = data(s.server)?.let {
        "${s.levelId} ${it.number("getLastSaved")} ${it.number("getLastFullBackup")}"
    }

    private fun data(server: MinecraftServer): Any? =
        Class.forName(DATA).getMethod("get", MinecraftServer::class.java).invoke(null, server)

    private fun Any.number(getter: String) = javaClass.getMethod(getter).invoke(this) as Long

    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (_: ClassNotFoundException) {
            // Without the mod.
        } catch (e: Exception) {
            PermaLan.LOG.warn("SimpleBackups: {}", e.toString())
        }
    }
}
