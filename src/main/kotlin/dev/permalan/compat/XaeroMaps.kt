// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.PermaLanClient
import dev.permalan.mixin.MinecraftServerAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.world.level.storage.LevelResource
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Xaero's maps have one map and one list of waypoints for a server, and others for a world of this computer. A permanent
 * world is now the one and then the other, and each time in another folder, so with every change of host the map began
 * again and the waypoints were gone. Whoever has been a guest in a world goes on with that map while hosting it. What is
 * not on it yet is taken from the world once, as the maps themselves do with a world of this computer.
 */
object XaeroMaps {
    private const val SHARED = "Multiplayer_127.0.0.1"
    private const val SURFACE = Int.MAX_VALUE

    /** Larger than an empty region file. */
    private const val REGION_BYTES = 8192L
    private val ADDRESS = Regex(XaeroFiles.SERVER + "permalan-\\w+")
    private val REGION = Regex("""r\.(-?\d+)\.(-?\d+)\.mca""")
    private val MAP = Regex("""(-?\d+)_(-?\d+)\.(zip|xaero)""")

    /** [node]: how the maps call this world inside of [root], null when they stay as they are. */
    private class Place(server: IntegratedServer?, val cloudId: String?, val root: String, val node: String?) {
        val hosting = server != null

        /** A world that has been left must not stay in memory for this. */
        private val server = WeakReference(server)

        /** For each dimension the regions which are in the world and not on the map. */
        val missing = ConcurrentHashMap<String, MutableSet<Long>>()

        fun isAt(server: IntegratedServer?, cloudId: String?) =
            hosting == (server != null) && if (hosting) this.server.get() === server else this.cloudId == cloudId
    }

    @Volatile
    private var place: Place? = null

    @Volatile
    private var broken = false

    /** [ASK]: the next question of this thread whether the map is drawn from the world is answered with yes. */
    private val fromWorld = ThreadLocal<Int>()
    private const val ASK = 1
    private const val ASKED = 2

    // ---- which map

    /** The folder of the map or of the waypoints. */
    @JvmStatic
    fun root(name: String?): String? {
        // As long as its number is not known the map goes on where it has always been.
        val original = if (name != null && ADDRESS.matches(name)) XaeroFiles.SERVER + SameWorld.way else name
        return orElse(original) { place()?.let { known(it, original) } ?: original }
    }

    private fun known(p: Place, original: String?): String? =
        when {
            original == null || p.node == null -> original
            p.hosting -> p.root
            original.startsWith(XaeroFiles.SERVER) && original != XaeroFiles.ANY -> p.root
            else -> original
        }

    /** The same for the minimap, which has a class of its own for it. */
    @JvmStatic
    fun rootPath(original: Any?): Any? = orElse(original) {
        val name = original.toString()
        val root = root(name)
        if (original == null || root == name) return original
        original.javaClass.getMethod("root", String::class.java).invoke(null, root)
    }

    /** The minimap's name for the world the player is in. */
    @JvmStatic
    fun node(original: String?): String? = orElse(original) { place()?.takeIf { it.hosting }?.node ?: original }

    private fun place(): Place? {
        if (broken) return null
        val mc = Minecraft.getInstance()
        val server = mc.singleplayerServer
        val guestIn = if (server != null) null else ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST }?.cloudId ?: return null
        place?.let { if (it.isAt(server, guestIn)) return it }
        return synchronized(this) {
            place?.takeIf { it.isAt(server, guestIn) } ?: find(mc, server, guestIn).also { place = it }
        }
    }

    private fun find(mc: Minecraft, server: IntegratedServer?, guestIn: String?): Place {
        val nowhere = Place(server, guestIn, SHARED, null)
        val game = mc.gameDirectory.toPath()
        val levelId = server?.let { (it as MinecraftServerAccessor).storageSource.levelId }
        val cloudId = guestIn ?: levelId?.let { PermaLanClient.store.binding(it)?.cloudId } ?: return nowhere
        val short = cloudId.take(8)
        val node = if (server != null) {
            XaeroFiles.node(server.getWorldPath(LevelResource.ROOT).resolve(NUMBER))
        } else {
            copies(game, cloudId, short).firstNotNullOfOrNull { XaeroFiles.node(it.resolve(NUMBER)) }
        } ?: return nowhere
        val files = XaeroFiles(folder(game, "xaero/world-map", "XaeroWorldMap"), folder(game, "xaero/minimap", "XaeroWaypoints"))
        // Who has always been the host keeps the map of the world: there is no other one to go on with.
        val root = files.root(SHARED, node) ?: if (server != null) return nowhere else SHARED
        files.gather(root, node)
        val own = Regex(".*-$short(-\\d+)?")
        val now = levelId?.let(::inMinimap)
        files.gatherHosted({ it == now || own.matches(it) }, root, node)
        PermaLan.LOG.info("Xaero's maps: this world has the same map as a guest and as host ({})", if (server != null) "host" else "guest")
        return Place(server, guestIn, root, node)
    }

    /** Where this computer has a copy of the world, from an earlier time as host or as the next one. */
    private fun copies(game: Path, cloudId: String, short: String): List<Path> {
        val own = Regex(".*-$short(-\\d+)?")
        val saves = game.resolve("saves")
        val worlds = if (!Files.isDirectory(saves)) emptyList() else Files.newDirectoryStream(saves).use { all -> all.filter { own.matches(it.fileName.toString()) } }
        val bound = PermaLanClient.store.bindingForCloud(cloudId)?.let { saves.resolve(it.levelId) }
        return listOfNotNull(bound) + worlds + game.resolve("permalan-cache").resolve(cloudId).resolve("staging")
    }

    private fun folder(game: Path, now: String, before: String): Path =
        game.resolve(now).takeIf { Files.isDirectory(it) } ?: game.resolve(before).takeIf { Files.isDirectory(it) } ?: game.resolve(now)

    private fun inMinimap(levelId: String) = levelId.replace("_", "%us%").replace("[", "%lb%").replace("]", "%rb%")

    // ---- what is missing on it

    /** Map thread: the maps have looked which regions there are. */
    @JvmStatic
    fun detected(saveLoad: Any): Unit = orElse(Unit) {
        val p = hosted() ?: return
        val processor = saveLoad.javaClass.getDeclaredField("mapProcessor").apply { isAccessible = true }.get(saveLoad)
        if (processor.ask("getCurrentWorldId") != p.root || processor.ask("getCurrentMWId") != p.node) return
        val dimension = processor.ask("getCurrentDimId") as? String ?: return
        val regions = (processor.ask("getWorldDataHandler")!!.ask("getWorldDir") as? Path)?.resolve("region") ?: return
        val map = saveLoad.ask("getMWSubFolder", p.root, dimension, p.node) as Path
        val drawn = names(map).mapNotNullTo(HashSet()) { MAP.matchEntire(it)?.let(::key) }
        val version = processor.ask("getGlobalVersion")
        val layer = processor.ask("getMapWorld")!!.ask("getCurrentDimension")!!.ask("getLayeredMapRegions")!!.ask("getLayer", SURFACE)!!
        val detection = Class.forName("xaero.map.file.RegionDetection", true, saveLoad.javaClass.classLoader).constructors.single { it.parameterCount == 8 }
        val missing = ConcurrentHashMap.newKeySet<Long>()
        for (name in names(regions)) {
            val found = REGION.matchEntire(name) ?: continue
            if (key(found) in drawn || Files.size(regions.resolve(name)) <= REGION_BYTES) continue
            val (x, z) = found.destructured
            layer.ask("addRegionDetection", detection.newInstance(p.root, dimension, p.node, x.toInt(), z.toInt(), null as File?, version, true))
            missing.add(key(found))
        }
        p.missing[dimension] = missing
        if (missing.isNotEmpty()) PermaLan.LOG.info("Xaero's maps: {} regions of {} are taken from the world, {} were on the map", missing.size, dimension, drawn.size)
    }

    /** Game thread: a region of the map is wanted, and may have to be made. */
    @JvmStatic
    fun wanted(processor: Any, layer: Int, x: Int, z: Int, create: Boolean) {
        val p = place
        if (p == null || !create || layer != SURFACE || p.missing.isEmpty() || broken) return
        orElse(Unit) {
            if (p === hosted() && p.missing[processor.ask("getCurrentDimId")]?.contains(key(x, z)) == true) fromWorld.set(ASK)
        }
    }

    /** Game thread: it is there. One that was made for this is kept on the map as soon as the world has been read. */
    @JvmStatic
    fun given(region: Any?) {
        val made = (fromWorld.get() ?: return) == ASKED
        fromWorld.remove()
        if (!made || region !is Filled) return
        orElse(Unit) {
            region.ask("setResaving", true)
            region.ask("setBeingWritten", true)
            region.`permalan$filling`()
        }
    }

    /** The world's folder is only known to the maps when they draw from the world. */
    @JvmStatic
    fun preparing(on: Boolean) {
        if (on && hosted() != null) fromWorld.set(ASK) else fromWorld.remove()
    }

    /** True once after it was asked for. */
    @JvmStatic
    fun isFromWorld(): Boolean {
        if (place == null || fromWorld.get() != ASK) return false
        fromWorld.set(ASKED)
        return true
    }

    /** Where the maps put what they have taken from the world. */
    @JvmStatic
    fun converted(original: String): String = hosted()?.node ?: original

    /** It is on the map now, and goes on like the others, unless the maps would still take the world's file for theirs. */
    @JvmStatic
    fun filled(region: Any): Boolean = orElse(false) {
        if (!isMap(region) || isWorldFile(region.ask("getRegionFile") as File?)) return false
        place?.missing?.get(region.ask("getDimId"))?.remove(key(region.ask("getRegionX") as Int, region.ask("getRegionZ") as Int))
        true
    }

    @JvmStatic
    fun isWorldFile(file: File?): Boolean = file != null && file.name.endsWith(".mca")

    /** Not drawn from the world, but from the map's own file. */
    @JvmStatic
    fun isMap(region: Any): Boolean = orElse(false) { region.ask("isNormalMapData") == true }

    /** What a region of the map can say about itself, see `XaeroRegionMixin`. */
    interface Filled {
        /** It is being taken from the world. */
        fun `permalan$filling`()
    }

    private fun hosted(): Place? = place?.takeIf { it.node != null && it.hosting && !broken && it.isAt(Minecraft.getInstance().singleplayerServer, null) }

    // ----

    private fun key(at: MatchResult) = key(at.groupValues[1].toInt(), at.groupValues[2].toInt())

    private fun key(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

    private fun names(folder: Path): List<String> =
        if (!Files.isDirectory(folder)) emptyList() else Files.newDirectoryStream(folder).use { files -> files.map { it.fileName.toString() } }

    private val methods = ConcurrentHashMap<Pair<Class<*>, String>, Method>()

    private fun Any.ask(name: String, vararg with: Any?): Any? =
        methods.getOrPut(javaClass to "$name/${with.size}") {
            javaClass.methods.first { m ->
                m.name == name && m.parameterCount == with.size && m.parameterTypes.withIndex().all { (i, t) -> with[i] == null || t.kotlin.javaObjectType.isInstance(with[i]) }
            }
        }.invoke(this, *with)

    /** A version of the maps that is different inside keeps two maps, as without this. */
    private inline fun <T> orElse(original: T, action: () -> T): T = try {
        action()
    } catch (t: Throwable) {
        if (!broken) PermaLan.LOG.warn("Xaero's maps: a world has one map as a guest and another one as host", t)
        broken = true
        original
    }

    private const val NUMBER = "xaeromap.txt"
}
