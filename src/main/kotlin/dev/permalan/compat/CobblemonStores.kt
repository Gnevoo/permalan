// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import net.minecraft.server.MinecraftServer

/**
 * Cobblemon writes the parties and PCs that have changed every 30 seconds. A Pokémon caught in between would be
 * neither in the world nor with its trainer after a power cut, so they are written with the players.
 */
object CobblemonStores {
    private const val PLAYERS_NANOS = 5_000_000_000L

    /** Folders of the world where it and its addons write. */
    val folders: List<String>
        get() = (listOf("pokemon", "cobblemonplayerdata", "pokedex") + players?.folders().orEmpty()).distinct()

    private val save: ((MinecraftServer) -> Unit)? by lazy {
        try {
            val mod = Class.forName("com.cobblemon.mod.common.Cobblemon")
            val instance = mod.getField("INSTANCE").get(null)
            val storage = mod.getMethod("getStorage").invoke(instance)
            val factories = storage.javaClass.getDeclaredField("factories").apply { isAccessible = true }
            val file = Class.forName("com.cobblemon.mod.common.api.storage.factory.FileBackedPokemonStoreFactory")
            val saveAll = file.methods.first { it.name == "saveAll" && it.parameterCount == 1 }
            val dirty = file.getDeclaredField("dirtyStores").apply { isAccessible = true };
            { server ->
                for (f in factories.get(storage) as Iterable<*>) {
                    if (file.isInstance(f) && (dirty.get(f) as Collection<*>).isNotEmpty()) saveAll.invoke(f, server.registryAccess())
                }
            }
        } catch (_: ClassNotFoundException) {
            null
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: Cobblemon's Pokémon are only copied when it saves them itself: {}", e.toString())
            null
        }
    }

    /**
     * What it and its addons know about each player: the Pokédex, the first partner, the moves. It writes some of that every
     * 30 seconds and the rest only when they leave, which for the next host is too late.
     */
    private class Players(private val manager: Any) {
        private val saveAll = manager.javaClass.getMethod("saveAllStores")
        private val writer = manager.javaClass.getMethod("getSaveExecutor").invoke(manager) as ExecutorService

        fun save() {
            saveAll.invoke(manager)
            writer.submit(Runnable {}).get(2, TimeUnit.SECONDS) // the files are written there, one after another
        }

        fun folders(): List<String> = (manager.javaClass.getMethod("getFactories").invoke(manager) as Map<*, *>).values.mapNotNull {
            try {
                val backend = it!!.javaClass.getMethod("getBackend").invoke(it)
                backend.javaClass.getMethod("getSubfolder").invoke(backend) as? String
            } catch (_: ReflectiveOperationException) {
                null // in a database, or in a way of its own
            }
        }
    }

    private var playersFail = false

    /** Each world may have a new one. */
    private val players: Players?
        get() = if (playersFail) null else try {
            val mod = Class.forName("com.cobblemon.mod.common.Cobblemon")
            Players(mod.getMethod("getPlayerDataManager").invoke(mod.getField("INSTANCE").get(null)))
        } catch (e: Throwable) {
            playersFail = true
            if (e !is ClassNotFoundException) {
                PermaLan.LOG.info("Replica: Cobblemon's data of the players is only copied when it saves it itself: {}", (e.cause ?: e).toString())
            }
            null
        }

    private var playersAt = 0L

    val present: Boolean get() = save != null

    /** [all]: nothing may be missing, otherwise the next time is near. */
    fun save(server: MinecraftServer, all: Boolean) {
        try {
            save?.invoke(server)
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: Cobblemon could not save: {}", e.toString())
        }
        val now = System.nanoTime()
        if (!all && now - playersAt < PLAYERS_NANOS) return
        playersAt = now
        try {
            players?.save()
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: Cobblemon could not save the data of the players: {}", (e.cause ?: e).toString())
        }
    }
}
