package dev.permalan.compat

import dev.permalan.PermaLan
import net.minecraft.server.MinecraftServer

/**
 * Cobblemon writes the parties and PCs that have changed every 30 seconds. A Pokémon caught in between would be
 * neither in the world nor with its trainer after a power cut, so they are written with the players.
 */
object CobblemonStores {
    /** Folders of the world where it writes. */
    val FOLDERS = listOf("pokemon", "cobblemonplayerdata", "pokedex")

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

    val present: Boolean get() = save != null

    fun save(server: MinecraftServer) {
        try {
            save?.invoke(server)
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: Cobblemon could not save: {}", e.toString())
        }
    }
}
