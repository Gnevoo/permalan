// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.permalan.PermaLan
import dev.permalan.mixin.MinecraftServerAccessor
import dev.permalan.util.AtomicFiles
import dev.permalan.world.WorldDeletion
import net.minecraft.client.Minecraft
import java.nio.file.Files
import java.nio.file.Path

/** This computer's part of deleting a permanent world. */
object WorldRemoval {
    /** The world is open here, or the last of it is still on its way to the cloud. */
    fun isInUse(mc: Minecraft, levelId: String): Boolean =
        HostController.isHosting() || ExitSync.running ||
            mc.singleplayerServer?.let { (it as MinecraftServerAccessor).storageSource.levelId == levelId } == true

    /**
     * The world becomes a backup, and nothing here remembers it any more. Returns the backup, or null if there was no
     * world here. If it fails, the player still has the world in the list and can try again. Worker thread.
     */
    fun takeOff(mc: Minecraft, levelId: String, cloudId: String, worldName: String): Path? {
        val folder = WorldDeletion.worldFolder(mc.levelSource.baseDir, levelId)
        val backup = if (Files.isDirectory(folder)) Backups.store(mc).adoptReplaced(folder, worldName) else null
        PermaLanClient.store.unbind(levelId)
        ServerListBridge.removePermanentEntries(mc, cloudId)
        val cache = mc.gameDirectory.toPath().resolve("permalan-cache")
        runCatching { AtomicFiles.deleteRecursively(WorldDeletion.worldFolder(cache, cloudId)) }
            .onFailure { PermaLan.LOG.warn("Some temporary files of the deleted world are left: {}", it.toString()) }
        return backup
    }
}
