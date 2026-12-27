// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import net.minecraft.server.MinecraftServer
//? if >=1.21.2
//import dev.permalan.mixin.SavedDataWritesAccessor

/**
 * What is still on its way to the files after a save: Minecraft since 1.21.2 writes the data of the dimensions (maps,
 * raids, much of what mods keep) on other threads, and so does Fast Async World Save with that and level.dat.
 */
object BackgroundSaves {
    private val writer: Executor? by lazy {
        runCatching {
            Class.forName("com.fastasyncworldsave.FastAsyncWorldSave").getField("threadPool").get(null) as Executor
        }.getOrNull()
    }

    /** Server thread: writes what has changed in the data of the dimensions and, since 26.1, of the whole server. */
    fun saveData(server: MinecraftServer) {
        //? if >=26.1
        //server.dataStorage.scheduleSave()
        for (level in server.allLevels) {
            //? if >=1.21.2 {
            /*level.dataStorage.scheduleSave()
            *///?} else
            level.dataStorage.save()
        }
    }

    /** Done when everything that has been saved so far is in the files; null when it already is. */
    fun pending(server: MinecraftServer): CompletableFuture<*>? {
        val all = ArrayList<CompletableFuture<*>>()
        writer?.let { runCatching { all += CompletableFuture.runAsync({}, it) } }
        //? if >=1.21.2
        //server.allLevels.mapNotNullTo(all) { (it.dataStorage as? SavedDataWritesAccessor)?.`permalan$pending`() }
        //? if >=26.1
        //(server.dataStorage as? SavedDataWritesAccessor)?.let { all += it.`permalan$pending`() }
        all.removeIf { it.isDone }
        return if (all.isEmpty()) null else CompletableFuture.allOf(*all.toTypedArray()).exceptionally { null }
    }
}
