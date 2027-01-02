// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.permalan.PermaLan
//? if >=1.19.4 {
import net.minecraft.core.registries.BuiltInRegistries
//?} else
/*import net.minecraft.core.Registry as BuiltInRegistries*/
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * An installed mod as the loader describes it. [files] is where its contents are: a jar, or a folder (Fabric
 * hands out the root inside the jar). [declaresLibrary]: it calls itself a library, which alone proves nothing.
 */
data class InstalledMod(
    val id: String,
    val name: String,
    val files: List<Path>,
    val declaresLibrary: Boolean = false,
)

/**
 * Whether a mod leaves something in the world: blocks, items, creatures or terrain. Opening the world without
 * such a mod deletes them, so when nothing can be found out the answer is yes.
 */
object ModContent {
    private val CONTENT_ASSETS = listOf("blockstates", "items", "models/item")
    private val CONTENT_DATA = listOf("worldgen", "structure", "structures", "dimension", "dimension_type")
    private const val MAX_NESTED_DEPTH = 3

    /** Installed mods don't change while the game runs, so each one is looked at only once. */
    private val cache = ConcurrentHashMap<String, Boolean>()

    fun touchesWorld(id: String): Boolean {
        val mod = PermaLan.installedMods().firstOrNull { it.id == id } ?: return true
        return cache.computeIfAbsent(id) { hasFiles(mod.files) || hasRegistered(id) }
    }

    fun hasFiles(files: List<Path>): Boolean {
        if (files.isEmpty()) return true
        return try {
            files.any { path -> if (Files.isDirectory(path)) folderHasContent(path) else jarHasContent(path) }
        } catch (e: Exception) {
            PermaLan.LOG.debug("Could not look into {}: {}", files, e.toString())
            true
        }
    }

    private fun hasRegistered(id: String): Boolean = try {
        listOf(BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM, BuiltInRegistries.ENTITY_TYPE)
            // Before 1.11 mods may have capitals in their id, which the game takes out of these names
            .any { registry -> registry.keySet().any { it.namespace.equals(id, ignoreCase = true) } }
    } catch (e: Exception) {
        true
    }

    /** "assets/<mod>/blockstates/x.json", "data/<any>/worldgen/…"; models that restyle vanilla items don't count. */
    private fun isContentPath(name: String): Boolean {
        val parts = name.split('/', limit = 3)
        if (parts.size < 3 || name.endsWith("/")) return false
        return when (parts[0]) {
            "assets" -> parts[1] != "minecraft" && CONTENT_ASSETS.any { parts[2].startsWith("$it/") }
            "data" -> CONTENT_DATA.any { parts[2].startsWith("$it/") }
            else -> false
        }
    }

    private fun jarHasContent(jar: Path): Boolean = ZipFile(jar.toFile()).use { zip ->
        val entries = zip.entries().asSequence().toList()
        entries.any { isContentPath(it.name) } ||
            entries.any { it.name.endsWith(".jar") && zip.getInputStream(it).use { s -> nestedHasContent(s, 1) } }
    }

    private fun nestedHasContent(input: InputStream, depth: Int): Boolean {
        if (depth > MAX_NESTED_DEPTH) return true
        val zip = ZipInputStream(input)
        while (true) {
            val entry = zip.nextEntry ?: return false
            if (isContentPath(entry.name)) return true
            if (entry.name.endsWith(".jar") && nestedHasContent(zip, depth + 1)) return true
        }
    }

    private fun folderHasContent(root: Path): Boolean {
        fun anyNamespace(kind: String, folders: List<String>, skipMinecraft: Boolean): Boolean {
            val dir = root.resolve(kind)
            if (!Files.isDirectory(dir)) return false
            return Files.newDirectoryStream(dir).use { namespaces ->
                namespaces.any { ns ->
                    val name = ns.fileName.toString().trimEnd('/')
                    !(skipMinecraft && name == "minecraft") && folders.any { Files.isDirectory(ns.resolve(it)) }
                }
            }
        }
        return anyNamespace("assets", CONTENT_ASSETS, true) || anyNamespace("data", CONTENT_DATA, false)
    }
}
