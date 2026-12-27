// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.hopline.compat.compoundOrEmpty
import dev.hopline.compat.stringOr
import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.PermaLanClient
import dev.permalan.mixin.MinecraftServerAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.world.level.storage.LevelResource
import java.io.File
import java.lang.ref.WeakReference
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * Many mods keep something for each world: bookmarks, maps, plans. They know a world by the address of its server or by
 * its folder, and for a permanent world both change with the host. So its address is always the same for them (see
 * [address]), which is enough for every mod as long as the player is a guest. The mods that are asked about here also go
 * on with the same things when the player becomes the host, and back: where they were used last.
 */
object SameWorld {
    /** How a guest really gets to the host: for the maps, which have known the world by it until 1.4.0. */
    @Volatile
    var way: String = LOOPBACK
        private set

    /** The address that other mods see. [host] is only where the connection goes. */
    fun address(cloudId: String, host: String): String {
        way = host.takeUnless { ':' in it } ?: LOOPBACK
        return WorldTraces.key(cloudId)
    }

    private class Here(server: IntegratedServer?, val cloudId: String, val name: String, val traces: WorldTraces) {
        val hosting = server != null
        private val server = WeakReference(server)

        /** Once for each session, or a mod would read from one place and write to another. */
        val chosen = ConcurrentHashMap<String, Any>()

        fun isAt(server: IntegratedServer?, cloudId: String?) =
            hosting == (server != null) && if (hosting) this.server.get() === server else this.cloudId == cloudId
    }

    @Volatile
    private var here: Here? = null

    @Volatile
    private var broken = false

    private fun here(): Here? {
        if (broken) return null
        val mc = Minecraft.getInstance()
        val server = mc.singleplayerServer
        val join = if (server != null) null else ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST } ?: return null
        here?.let { if (it.isAt(server, join?.cloudId)) return it }
        val store = PermaLanClient.store
        val level = server?.let { (it as MinecraftServerAccessor).storageSource.levelId }
        val cloudId = join?.cloudId ?: level?.let { store.binding(it)?.cloudId } ?: return null
        val name = join?.worldName ?: server!!.worldData.levelName
        val traces = WorldTraces(cloudId, name, setOfNotNull(level, store.bindingForCloud(cloudId)?.levelId))
        return Here(server, cloudId, name, traces).also { here = it }
    }

    /** JEI's bookmarks and history. */
    @JvmStatic
    fun jei(original: Optional<Path>): Optional<Path> = orElse(original) {
        val path = original.orElse(null) ?: return original
        Optional.of(last("jei", path) { ofJei(path.parent.parent) })
    }

    /** JourneyMap's map and waypoints. [number] is how it calls the world itself. */
    @JvmStatic
    fun journeyMap(original: File?, number: String?): File? = orElse(original) {
        val path = original?.toPath() ?: return original
        last("journeymap", path) {
            val own = number ?: Minecraft.getInstance().singleplayerServer?.let { WorldTraces.journeyMapNumber(it.getWorldPath(LevelResource.ROOT)) }
            ofJourneyMap(path.parent.parent, own)
        }.toFile()
    }

    /** The plans of Litematica and what MiniHUD shows: it is a name there. */
    @JvmStatic
    fun plans(original: String?): String? = orElse(original) {
        val h = here() ?: return original
        if (original == null) return null
        h.chosen.getOrPut("plans|$original") {
            val config = Minecraft.getInstance().gameDirectory.toPath().resolve("config")
            val names = listOfNotNull(original, WorldTraces.key(h.cloudId), h.name, nameAsHost(h.cloudId)).distinct()
            h.traces.newestName(config, names) ?: original
        } as String
    }

    /** What the world of this computer calls itself, which need not be what guests are told. */
    private fun nameAsHost(cloudId: String): String? = runCatching {
        val level = PermaLanClient.store.bindingForCloud(cloudId)?.levelId ?: return null
        val file = Minecraft.getInstance().levelSource.baseDir.resolve(level).resolve("level.dat")
        dev.hopline.compat.readNbtFile(file).compoundOrEmpty("Data").stringOr("LevelName", "").ifEmpty { null }
    }.getOrNull()

    private inline fun last(mod: String, original: Path, crossinline all: WorldTraces.() -> List<Path>): Path {
        val h = here() ?: return original
        return h.chosen.getOrPut("$mod|$original") {
            WorldTraces.newest(h.traces.all(), original).also {
                if (it != original) PermaLan.LOG.info("{} goes on in the folder {} and not in {}", mod, it.fileName, original.fileName)
            }
        } as Path
    }

    private inline fun <T> orElse(original: T, action: () -> T): T = try {
        action()
    } catch (e: Exception) {
        if (!broken) PermaLan.LOG.warn("Other mods keep their things for this world twice, as a guest and as host", e)
        broken = true
        original
    }

    private const val LOOPBACK = "127.0.0.1"
}
