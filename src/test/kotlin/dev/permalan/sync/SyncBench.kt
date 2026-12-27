// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir

/**
 * Not a test: how long the copy of a real world takes. PERMALAN_BENCH=<folder of a world>, and
 * PERMALAN_THREADS=1 is how it was before 1.4.
 */
@EnabledIfEnvironmentVariable(named = "PERMALAN_BENCH", matches = ".+")
class SyncBench {
    @field:TempDir
    lateinit var tmp: Path

    init {
        System.getenv("PERMALAN_THREADS")?.let { System.setProperty("permalan.sync.threads", it) }
    }

    private fun <T> time(what: String, work: () -> T): T {
        val t = System.nanoTime()
        return work().also { println("BENCH ${Parallel.threads} threads, $what: ${(System.nanoTime() - t) / 1_000_000} ms") }
    }

    @Test
    fun `copy of a world`() {
        val from = Path.of(System.getenv("PERMALAN_BENCH"))
        val world = tmp.resolve("world")
        Files.walk(from).use { s ->
            for (f in s) world.resolve(from.relativize(f).toString()).let { if (Files.isDirectory(f)) Files.createDirectories(it) else Files.copy(f, it, StandardCopyOption.COPY_ATTRIBUTES) }
        }
        val packs = tmp.resolve("packs")
        SnapshotBuilder().build(world, null, 1, tmp.resolve("warm"))
        val first = time("the whole world") { SnapshotBuilder().build(world, null, 1, packs) }
        println("BENCH ${first.stats}")
        val region = first.manifest.regions.keys.first()
        val file = world.resolve(region)
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()))
        time("one file saved again, all files read") { SnapshotBuilder().build(world, first.manifest, 2, packs) }
        time("one file saved again, known files") { SnapshotBuilder().build(world, first.manifest, 2, packs, known = first.stamps) }
        for (i in 1..2) time("written to an empty folder ($i)") { WorldMaterializer.materialize(first.manifest, tmp.resolve("copy$i"), LocalPackStore(packs)) }
    }
}
