// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The folders of Xaero's World Map ([maps]) and Xaero's Minimap ([waypoints]): one folder for each server or world, in it
 * one for each dimension, and in a server's dimension everything of one world under its [node].
 */
internal class XaeroFiles(private val maps: Path, private val waypoints: Path) {
    /** Whether this player has already been in that world as a guest. */
    fun knows(root: String, node: String): Boolean =
        dimensions(maps.resolve(root)).any { d -> list(d.resolve(node)).any { it.endsWith(".zip") } } ||
            dimensions(waypoints.resolve(root)).any { waypointFile(it, node) != null }

    /**
     * The folder in which the map of that world goes on: [first] when it is there, otherwise the one that has the most of
     * it. It is not moved, because the maps may still be closing it at that moment. Null without any.
     */
    fun root(first: String, node: String): String? = listOf(first, ANY).firstOrNull { knows(it, node) }
        ?: (list(maps) + list(waypoints)).distinct().sorted().filter { it.startsWith(SERVER) && knows(it, node) }
            .maxByOrNull { root -> dimensions(maps.resolve(root)).sumOf { list(it.resolve(node)).size } }

    /**
     * Another address of the same world, for instance in the same house, had a map of its own: it moves to [root]. What
     * is there already stays as it is, and what would have replaced it stays where it was.
     */
    fun gather(root: String, node: String) {
        for (other in list(maps)) {
            if (!other.startsWith(SERVER) || other == root || other == ANY) continue
            for (dimension in dimensions(maps.resolve(other))) {
                val from = dimension.resolve(node)
                if (Files.isDirectory(from)) move(from, maps.resolve(root).resolve(dimension.fileName.toString()).resolve(node))
            }
        }
        for (other in list(waypoints)) {
            if (!other.startsWith(SERVER) || other == root || other == ANY) continue
            for (dimension in dimensions(waypoints.resolve(other))) {
                waypointFile(dimension, node)?.let { add(it, root, dimension.fileName.toString(), node) }
            }
        }
    }

    /** The waypoints this player has set in that world while hosting it. [folders]: how the minimap calls the world. */
    fun gatherHosted(folders: (String) -> Boolean, root: String, node: String) {
        for (other in list(waypoints)) {
            if (other.startsWith(SERVER) || !folders(other)) continue
            for (dimension in dimensions(waypoints.resolve(other))) {
                val file = dimension.resolve("waypoints.txt")
                if (Files.isRegularFile(file)) add(file, root, dimension.fileName.toString(), node)
            }
        }
    }

    /** Once for each state of a file: a waypoint that is deleted later must not come back. */
    private fun add(from: Path, root: String, dimension: String, node: String) {
        val seen = waypoints.resolve(root).resolve(SEEN)
        val mark = "${waypoints.relativize(from).toString().replace('\\', '/')}|${Files.getLastModifiedTime(from).toMillis()}|${Files.size(from)}"
        if (Files.isRegularFile(seen) && mark in Files.readAllLines(seen, UTF_8)) return
        val folder = waypoints.resolve(root).resolve(dimension)
        val to = waypointFile(folder, node) ?: folder.resolve("${node}_1.txt")
        val theirs = Files.readAllLines(from, UTF_8)
        if (theirs.any { it.startsWith(WAYPOINT) }) {
            Files.createDirectories(folder)
            val before = if (Files.exists(to)) Files.readAllLines(to, UTF_8) else null
            val merged = if (before == null) theirs else merge(before, theirs)
            if (merged != before) {
                if (before != null) Files.copy(to, folder.resolve("${to.fileName}.permalan-backup"), REPLACE_EXISTING)
                val part = folder.resolve("${to.fileName}.permalan-part")
                Files.write(part, merged, UTF_8)
                Files.move(part, to, REPLACE_EXISTING)
            }
        }
        Files.createDirectories(seen.parent)
        Files.write(seen, (if (Files.exists(seen)) Files.readAllLines(seen, UTF_8) else emptyList()) + mark, UTF_8)
    }

    private fun waypointFile(dimension: Path, node: String): Path? =
        list(dimension).filter { it.startsWith("${node}_") && it.endsWith(".txt") }.minOrNull()?.let(dimension::resolve)

    private fun move(from: Path, to: Path) {
        if (!Files.exists(to)) {
            Files.createDirectories(to.parent)
            if (moved(from, to)) return
            Files.createDirectories(to)
        }
        for (name in list(from)) {
            val file = from.resolve(name)
            // What the map draws from its own files is made again; an old picture next to a newer file would be wrong.
            if (name.startsWith("cache") || name == LOCK) continue
            if (Files.isDirectory(file)) move(file, to.resolve(name)) else if (!Files.exists(to.resolve(name))) moved(file, to.resolve(name))
        }
    }

    /** A file that is still open, on Windows also a folder with one, stays where it is until the next time. */
    private fun moved(from: Path, to: Path): Boolean = try {
        Files.move(from, to)
        true
    } catch (_: IOException) {
        false
    }

    private fun dimensions(root: Path): List<Path> = list(root).map(root::resolve).filter { Files.isDirectory(it) }

    companion object {
        const val SERVER = "Multiplayer_"

        /** Players can choose to have one map for all addresses. */
        const val ANY = "Multiplayer_Any Address"
        private const val LOCK = ".lock"
        private const val SEEN = "permalan.merged"
        private const val WAYPOINT = "waypoint:"

        /** How the maps call the world whose folder has this file, or null when none of them has given it a number yet. */
        fun node(file: Path): String? = try {
            Files.readAllLines(file, UTF_8).firstNotNullOfOrNull { ID.matchEntire(it.trim()) }?.let { "mw$" + it.groupValues[1] }
        } catch (_: IOException) {
            null
        }

        private val ID = Regex("""id:(-?\d+)""")

        /** [ours] and what only [theirs] has. The same place with the same name is the same waypoint, whatever its color. */
        fun merge(ours: List<String>, theirs: List<String>): List<String> {
            val known = ours.mapNotNullTo(HashSet(), ::place)
            return ours + theirs.filter { line -> place(line)?.let(known::add) == true }
        }

        private fun place(line: String): List<String>? =
            if (!line.startsWith(WAYPOINT)) null else line.split(':').takeIf { it.size > 9 }?.let { listOf(it[1], it[3], it[4], it[5]) }

        private fun list(folder: Path): List<String> {
            if (!Files.isDirectory(folder)) return emptyList()
            return Files.newDirectoryStream(folder).use { files -> files.map { it.fileName.toString() } }
        }
    }
}
