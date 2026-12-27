// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.client.ActiveJoin
import dev.permalan.client.PermaLanClient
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
        original?.let { home().distantHorizons(it.toPath(), dimension())?.toFile() }
    } catch (e: Exception) {
        warn(e)
        null
    }

    /** Null for the folder Voxy would take. */
    @JvmStatic
    fun voxy(original: Path?): Path? = try {
        original?.let { home().voxy(it) }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Voxy keeps its terrain apart as a guest and as host: {}", e.toString())
        null
    }

    private fun home(): LodHome {
        val mc = Minecraft.getInstance()
        return LodHome(
            mc.gameDirectory.toPath(),
            mc.levelSource.baseDir,
            cloudIdOf = { PermaLanClient.store.binding(it)?.cloudId },
            guestIn = { ActiveJoin.current()?.takeIf { it.role == ActiveJoin.ROLE_GUEST }?.cloudId },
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
) {
    private val saves = saves.toAbsolutePath().normalize()
    private val cache = game.toAbsolutePath().normalize().resolve("permalan-cache")

    /** Null if it is not a permanent world. */
    @Synchronized
    fun distantHorizons(original: Path, dimension: String): Path? {
        val own = folder(original) ?: return null
        val target = own.resolve("distant-horizons").resolve(dimension.replace(":", "@@").replace(UNSAFE, "_"))
        return settled(original, target, ::moveDatabase)
    }

    /** Null if it is not a permanent world. */
    @Synchronized
    fun voxy(original: Path): Path? {
        val target = folder(original)?.resolve("voxy") ?: return null
        // Every world reached through a tunnel had this address, only the port changed: it may be of another one.
        val anybodys = levelOf(original) == null && original.fileName.toString().startsWith("127.0.0.1")
        return settled(original, target) { from, to -> if (!anybodys) moveFolder(from, to) }
    }

    private fun folder(original: Path): Path? {
        val level = levelOf(original)
        val cloudId = if (level != null) cloudIdOf(level) else guestIn()
        return cloudId?.let { cache.resolve(it).resolve("lod") }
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

    private fun moveDatabase(from: Path, to: Path) {
        if (!Files.isRegularFile(from.resolve(DATABASE)) || Files.exists(to.resolve(DATABASE))) return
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

    private fun moveFolder(from: Path, to: Path) {
        if (!Files.isDirectory(from) || Files.exists(to)) return
        Files.createDirectories(to.parent)
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val DATABASE = "DistantHorizons.sqlite"
        val PARTS = listOf("-wal", "-shm")
        val UNSAFE = Regex("[^A-Za-z0-9@._-]")
    }
}
