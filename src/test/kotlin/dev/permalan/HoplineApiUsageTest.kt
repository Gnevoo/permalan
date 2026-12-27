// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertTrue

/**
 * PermaLAN may compile against and call only the names listed in `hopline-api.txt`, the mirror of
 * Hopline's PUBLIC_API.md. This test walks PL's own source trees and fails when anything else
 * from Hopline is mentioned, so a release of Hopline that drops an internal name breaks here.
 */
class HoplineApiUsageTest {

    @Test
    fun `PermaLAN only uses Hopline's public API`() {
        val root = projectRoot()
        val allowed = File(root, "hopline-api.txt").readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toSet()
        val offenders = sortedMapOf<String, MutableSet<String>>()
        for (tree in listOf("src/main", "src/test")) {
            val dir = File(root, tree)
            if (!dir.isDirectory) continue
            for (file in dir.walkTopDown()) {
                if (!file.isFile || (file.extension != "kt" && file.extension != "java")) continue
                for (match in HOPLINE_TYPE.findAll(file.readText(Charsets.UTF_8))) {
                    val name = match.value
                    if (name !in allowed) {
                        offenders.getOrPut(name) { sortedSetOf() }
                            .add(file.relativeTo(root).invariantSeparatorsPath)
                    }
                }
            }
        }
        val message = "Hopline names not listed in hopline-api.txt: " +
            offenders.entries.joinToString("; ") { (name, files) ->
                "$name in ${files.joinToString(", ")}"
            }
        assertTrue(offenders.isEmpty(), message)
    }

    /** Locates the project root by walking up from the test working directory. */
    private fun projectRoot(): File {
        var dir: File? = File(".").absoluteFile.normalize()
        while (dir != null) {
            if (File(dir, "hopline-api.txt").isFile) return dir
            dir = dir.parentFile
        }
        throw IllegalStateException("hopline-api.txt not found above ${File(".").absolutePath}")
    }

    private companion object {
        val HOPLINE_TYPE = Regex("dev\\.hopline\\.((?:[a-z0-9_]+\\.)*[A-Z][A-Za-z0-9_]*)")
    }
}
