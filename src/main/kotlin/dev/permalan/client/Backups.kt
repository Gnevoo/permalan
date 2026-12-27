// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.backup.BackupStore
import dev.permalan.client.ui.BackupsScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import java.nio.file.Path

/** Entry points to the backup manager (<gameDir>/permalan/backups). */
object Backups {
    fun dir(mc: Minecraft = Minecraft.getInstance()): Path = mc.gameDirectory.toPath().resolve("permalan").resolve("backups")

    private var cached: BackupStore? = null

    /** One shared instance: BackupStore serializes its own calls, so the startup cleanup and a download never race on backups.json. */
    @Synchronized
    fun store(mc: Minecraft = Minecraft.getInstance()): BackupStore {
        val d = dir(mc)
        cached?.let { if (it.dir == d) return it }
        return BackupStore(d).also { cached = it }
    }

    private fun savesDir(mc: Minecraft): Path = mc.gameDirectory.toPath().resolve("saves")

    @JvmStatic
    fun open(parent: Screen?) {
        val mc = Minecraft.getInstance()
        mc.show(BackupsScreen(parent, store(mc), savesDir(mc)))
    }

    /** True when there is at least one backup (cheap: lists one directory). */
    @JvmStatic
    fun any(): Boolean = try {
        java.nio.file.Files.list(dir()).use { st -> st.anyMatch { val n = it.fileName.toString(); n != "backups.json" && !n.startsWith(".") && !n.endsWith(".tmp") } }
    } catch (_: Exception) {
        false
    }

    /** Once per game start, off the render thread: move old "<levelId>.permalan-old" folders out of saves and auto-delete expired backups. */
    fun startupMaintenance(mc: Minecraft) {
        val t = Thread({
            try {
                val store = store(mc)
                val moved = store.migrateLegacy(savesDir(mc))
                if (moved > 0) PermaLan.LOG.info("Backups: moved {} old '.permalan-old' world copies out of saves", moved)
                val pruned = store.prune()
                if (pruned.count > 0) {
                    PermaLan.LOG.info("Backups: auto-deleted {} expired backup(s), {} MB freed", pruned.count, pruned.bytes / (1024 * 1024))
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Backups: startup maintenance failed: {}", e.toString())
            }
        }, "PermaLAN-Backups")
        t.isDaemon = true
        t.start()
    }
}
