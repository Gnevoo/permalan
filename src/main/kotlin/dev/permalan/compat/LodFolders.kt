// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.PermaLanClient
import dev.permalan.util.AtomicFiles
import net.minecraft.client.Minecraft
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Mods that draw far terrain (Distant Horizons, Voxy) keep it in one folder for a server and in the world's own folder
 * for a world of this computer. That folder is replaced whenever a newer copy of a permanent world arrives, so whoever
 * became the host started with nothing. A permanent world has one folder here for all of it, as a guest and as host.
 */
object LodFolders {
    private const val API = "com.seibel.distanthorizons.api"

    /** Distant Horizons asks for the folder of each dimension. Before 2.3 it cannot be told, and goes on as always. */
    fun register() {
        try {
            val loader = LodFolders::class.java.classLoader
            val api = try {
                Class.forName("$API.DhApi", true, loader)
            } catch (_: ClassNotFoundException) {
                return
            }
            val type = Class.forName("$API.interfaces.override.levelHandling.IDhApiSaveStructure", true, loader)
            val level = Class.forName("$API.interfaces.world.IDhApiLevelWrapper", true, loader)
            val dimension = level.getMethod("getDimensionName")
            val answer = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                when (method.name) {
                    "overrideFilePath" -> distantHorizons(args[0] as File?) { dimension.invoke(args[1]) as String }
                    // The lowest there is: a mod that has its own idea of the folder goes first.
                    "getPriority" -> 0
                    "getDelayedSetupComplete" -> true
                    "equals" -> self === args[0]
                    "hashCode" -> System.identityHashCode(self)
                    "toString" -> "PermaLAN"
                    else -> null
                }
            }
            val overrides = api.getField("overrides").get(null)
            // Of the interface: the class behind it need not be open to others.
            val injector = Class.forName("com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IOverrideInjector", true, loader)
            injector.methods.first { it.name == "bind" && it.parameterCount == 2 && !it.isBridge }.invoke(overrides, type, answer)
        } catch (e: Exception) {
            warn(e)
        } catch (e: LinkageError) {
            warn(e)
        }
    }

    private fun warn(e: Throwable) =
        PermaLan.LOG.warn("Distant Horizons keeps its terrain apart as a guest and as host: {}", e.toString())

    private fun distantHorizons(original: File?, dimension: () -> String): File? = try {
        original?.let { home.distantHorizons(it.toPath(), dimension())?.toFile() }
    } catch (e: Exception) {
        warn(e)
        null
    }

    /** Null for the folder Voxy would take. */
    @JvmStatic
    fun voxy(original: Path?): Path? = try {
        original?.let { home.voxy(it) }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Voxy keeps its terrain apart as a guest and as host: {}", e.toString())
        null
    }

    private val home by lazy {
        val mc = Minecraft.getInstance()
        LodHome(
            mc.gameDirectory.toPath(),
            mc.levelSource.baseDir,
            cloudIdOf = { PermaLanClient.store.binding(it)?.cloudId },
            guestIn = { ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST }?.cloudId },
            levelIdOf = { PermaLanClient.store.bindingForCloud(it)?.levelId },
        )
    }
}

/**
 * Which folder it is. The mod's own one says whether the player is the host: then it is inside the world ([saves]). It
 * may ask before the game itself knows that its server is there.
 */
internal class LodHome(
    game: Path,
    saves: Path,
    private val cloudIdOf: (levelId: String) -> String?,
    private val guestIn: () -> String?,
    /** The world of this computer that is the copy of a permanent one. */
    private val levelIdOf: (cloudId: String) -> String?,
) {
    private val saves = saves.toAbsolutePath().normalize()
    private val cache = game.toAbsolutePath().normalize().resolve("permalan-cache")

    /** The worlds whose own terrain has been looked for: only before anything of it is in use. */
    private val gathered = HashSet<String>()

    /** Null if it is not a permanent world. */
    @Synchronized
    fun distantHorizons(original: Path, dimension: String): Path? {
        val own = folder(original) ?: return null
        return settled(original, databaseFolder(own, dimension), ::moveDatabase)
    }

    /** Null if it is not a permanent world. */
    @Synchronized
    fun voxy(original: Path): Path? {
        val target = folder(original)?.resolve(VOXY) ?: return null
        // Every world reached through a tunnel had this address, only the port changed: it may be of another one.
        val anybodys = levelOf(original) == null && original.fileName.toString().startsWith("127.0.0.1")
        return settled(original, target) { from, to -> if (!anybodys) moveVoxy(from, to) }
    }

    private fun folder(original: Path): Path? {
        val level = levelOf(original)
        val cloudId = (if (level != null) cloudIdOf(level) else guestIn()) ?: return null
        val own = cache.resolve(cloudId).resolve(FOLDER)
        // A guest who has hosted it before: what they have of it is in their copy, which is not open now.
        if (level == null && gathered.add(cloudId)) levelIdOf(cloudId)?.let { gather(saves.resolve(it), own) }
        return own
    }

    private fun levelOf(folder: Path): String? {
        val path = folder.toAbsolutePath().normalize()
        return if (path.startsWith(saves) && path != saves) saves.relativize(path).getName(0).toString() else null
    }

    /** What there is already goes along the first time. If it is in use, it stays where it is for now. */
    private fun settled(original: Path, target: Path, move: (Path, Path) -> Unit): Path = try {
        move(original, target)
        target
    } catch (_: AtomicMoveNotSupportedException) {
        target // on another disk, and it can be many GB: it starts anew
    } catch (e: IOException) {
        PermaLan.LOG.warn("Far terrain stays in {} for now: {}", original, e.toString())
        original
    }

    companion object {
        /** In the folder of a world in the cache. */
        const val FOLDER = "lod"
        private const val VOXY = "voxy"
        private const val DATABASE = "DistantHorizons.sqlite"
        private val PARTS = listOf("-wal", "-shm")
        private val UNSAFE = Regex("[^A-Za-z0-9@._-]")

        /**
         * Takes the terrain out of a [world] that is not open, into [own]. A world is replaced by a newer copy before
         * the mods ask for their folder, and by then theirs would be gone with the old one.
         */
        fun gather(world: Path, own: Path) {
            if (!Files.isDirectory(world)) return
            val folders = try {
                Files.walk(world, DEEPEST).use { all -> all.filter { it.fileName.toString() == DATABASE && Files.isRegularFile(it) }.map { it.parent }.toArray().map { it as Path } }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Far terrain of {} not found: {}", world.fileName, e.toString())
                return
            }
            for (from in folders) dimensionOf(world.relativize(from))?.let { taken(from) { moveDatabase(from, databaseFolder(own, it)) } }
            taken(world) { moveVoxy(world.resolve(VOXY), own.resolve(VOXY)) }
        }

        private const val DEEPEST = 8

        private inline fun taken(from: Path, move: () -> Unit) = try {
            move()
        } catch (e: IOException) {
            PermaLan.LOG.warn("Far terrain left in {}: {}", from, e.toString())
        }

        /** The dimension that has its data in this folder of a world. Null for one of a mod on 1.12.2: its name is not there. */
        internal fun dimensionOf(data: Path): String? {
            val names = data.map { it.toString() }
            if (names.lastOrNull() != "data") return null
            val at = names.dropLast(1)
            return when {
                //? if <1.13 {
                /*at.isEmpty() -> "overworld:0"
                at == listOf("DIM-1") -> "the_nether:-1"
                at == listOf("DIM1") -> "the_end:1"
                *///?} else {
                at.isEmpty() -> "minecraft:overworld"
                at == listOf("DIM-1") -> "minecraft:the_nether"
                at == listOf("DIM1") -> "minecraft:the_end"
                at.size > 2 && at[0] == "dimensions" -> at[1] + ":" + at.drop(2).joinToString("/")
                //?}
                else -> null
            }
        }

        private fun databaseFolder(own: Path, dimension: String): Path =
            own.resolve("distant-horizons").resolve(dimension.replace(":", "@@").replace(UNSAFE, "_"))

        /** The larger one stays: a short visit as a guest does not cost what was made in many hours as the host. */
        private fun moveDatabase(from: Path, to: Path) {
            val database = from.resolve(DATABASE)
            if (!Files.isRegularFile(database)) return
            val there = to.resolve(DATABASE)
            if (Files.exists(there) && Files.size(there) >= Files.size(database)) return
            Files.createDirectories(to)
            // The rest of a database only belongs to that one.
            for (part in PARTS) Files.deleteIfExists(to.resolve(DATABASE + part))
            val moved = ArrayList<String>()
            try {
                for (name in listOf(DATABASE) + PARTS.map { DATABASE + it }) {
                    if (!Files.exists(from.resolve(name))) continue
                    Files.move(from.resolve(name), to.resolve(name), StandardCopyOption.ATOMIC_MOVE)
                    moved.add(name)
                }
            } catch (e: IOException) {
                for (name in moved.asReversed()) Files.move(to.resolve(name), from.resolve(name), StandardCopyOption.ATOMIC_MOVE)
                throw e
            }
        }

        private fun moveVoxy(from: Path, to: Path) {
            if (!Files.isDirectory(from)) return
            val replaces = Files.exists(to)
            if (replaces && sizeOf(to) >= sizeOf(from)) return
            Files.createDirectories(to.parent)
            val smaller = to.resolveSibling("$VOXY-old")
            if (replaces) {
                AtomicFiles.deleteRecursively(smaller)
                Files.move(to, smaller, StandardCopyOption.ATOMIC_MOVE)
            }
            try {
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                if (replaces) Files.move(smaller, to, StandardCopyOption.ATOMIC_MOVE)
                throw e
            }
            AtomicFiles.deleteRecursively(smaller)
        }

        private fun sizeOf(folder: Path): Long = Files.walk(folder).use { all -> all.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum() }
    }
}
