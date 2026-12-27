// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/**
 * What other mods have kept on this computer for one permanent world, under all the names it has had for them: its
 * address as a guest, its folder as a host ([levels]) and what they were before 1.4.0.
 */
internal class WorldTraces(cloudId: String, private val worldName: String, private val levels: Set<String> = emptySet()) {
    private val short = cloudId.take(SHORT)
    private val key = key(cloudId)
    private val copy = Regex(".*-${Regex.escape(short)}(-\\d+)?")

    /** JEI: `local/<folder>` and `server/<name> (<address> <port>)`. */
    fun ofJei(world: Path): List<Path> =
        folders(world.resolve("local")) { copy.matches(it) || it in levels } +
            folders(world.resolve("server")) { name -> name.contains("($key)") || loopback.matches(name) }

    private val loopback = Regex(Regex.escape(worldName) + " \\(127\\.0\\.0\\.1( \\d+)?\\)")

    /** JourneyMap: `sp/<folder>` and `mp/<name>_<number>`. Without its [number] when the host does not have the mod. */
    fun ofJourneyMap(data: Path, number: String?): List<Path> {
        val end = number?.takeIf { it.isNotEmpty() }?.let { "_" + safe(it) }
        return folders(data.resolve("sp")) { copy.matches(it) || it in levels || end != null && it.endsWith(end) } +
            folders(data.resolve("mp")) { if (end != null) it.endsWith(end) else it == safe(worldName) }
    }

    /** `litematica_<name>.json` and `<name>.json` of MiniHUD, or with `_dim_<dimension>` at the end. The name with the newest one. */
    fun newestName(config: Path, names: List<String>): String? {
        val all = folders(config) { it in PLANS }.flatMap { files(it, 1) }
        return names.mapNotNull { name ->
            val at = all.filter { f ->
                val of = f.fileName.toString().removePrefix(f.parent.fileName.toString() + "_")
                of == "$name.json" || of.startsWith("${name}_dim_")
            }.maxOfOrNull(::time)
            at?.let { name to it }
        }.maxByOrNull { it.second }?.first
    }

    companion object {
        private const val SHORT = 8
        private const val MOST_FILES = 20_000L
        private val PLANS = setOf("litematica", "minihud")

        /** The address other mods see for the world with this [cloudId], whatever way leads there today. */
        fun key(cloudId: String): String = "permalan-" + cloudId.take(SHORT)

        fun safe(name: String): String = name.replace(Regex("\\W+"), "~")

        /** How JourneyMap calls this world for the guests: it keeps that in the world itself, and does not use it as the host. */
        fun journeyMapNumber(world: Path): String? {
            val file = files(world.resolve("data"), 3).firstOrNull { it.fileName.toString().lowercase() in NUMBER_FILES } ?: return null
            val content = Files.readAllBytes(file)
            val plain = runCatching { GZIPInputStream(content.inputStream()).use { it.readBytes() } }.getOrDefault(content)
            return NUMBER.find(plain.toString(Charsets.ISO_8859_1))?.value
        }

        private val NUMBER_FILES = setOf("worlduuid.dat", "world_uuid.dat")
        private val NUMBER = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        /**
         * The folder where something has been written last: that is where the player goes on. [own] is the one the mod
         * would take, and does when there is nothing in any of them.
         */
        fun newest(folders: Collection<Path>, own: Path): Path =
            // A path is a list of its parts as well: with a plus alone, they would be looked through one by one.
            (folders + listOf<Path>(own)).distinct().mapNotNull { f -> files(f, Int.MAX_VALUE).maxOfOrNull(::time)?.let { f to it } }.maxByOrNull { it.second }?.first ?: own

        private fun time(file: Path): Long = try {
            Files.getLastModifiedTime(file).toMillis()
        } catch (_: IOException) {
            0L
        }

        private fun folders(parent: Path, which: (String) -> Boolean): List<Path> {
            if (!Files.isDirectory(parent)) return emptyList()
            return Files.newDirectoryStream(parent) { which(it.fileName.toString()) && Files.isDirectory(it) }.use { it.toList() }
        }

        private fun files(folder: Path, depth: Int): List<Path> = try {
            Files.walk(folder, depth, *emptyArray<FileVisitOption>()).use { all -> all.filter { Files.isRegularFile(it) }.limit(MOST_FILES).toList() }
        } catch (_: IOException) {
            emptyList()
        } catch (_: java.io.UncheckedIOException) {
            emptyList()
        }
    }
}
