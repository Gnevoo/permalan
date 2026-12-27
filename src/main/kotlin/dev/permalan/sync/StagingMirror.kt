// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkPosCheck
import dev.permalan.util.AtomicFiles
import dev.permalan.util.FileTimes
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Comparator
import java.util.stream.Collectors
import kotlin.io.path.writeText

object StagingMirror {
    data class MirrorStats(
        val copied: Int,
        val deleted: Int,
        val unchanged: Int,
        val bytesCopied: Long,
        val warnings: List<String> = emptyList(),
    )

    /** Test hook: runs after each copy attempt, before the source is checked again. */
    @Volatile internal var afterCopyHook: ((src: Path, attempt: Int) -> Unit)? = null

    internal const val MAX_COPY_ATTEMPTS = 5
    private const val VERIFIED_MARKER_SUFFIX = ".verified-b53"
    private const val MAX_PASSES = 3
    private const val PASS_DELAY_MILLIS = 100L
    /** Older temp files are leftovers of a crash, not a write in progress. */
    private const val TRANSIENT_FRESH_MILLIS = 60_000L

    /** Makes `staging` an exact copy of `world` (recursively), copying only files whose size or
     *  lastModifiedTime differ, deleting files/dirs in staging that no longer exist in world.
     *  Skips `session.lock` and `voxy`. Copies with a stable-copy loop (B53) and keeps the source mtime so mtimes
     *  match next time. On the first mirror against a new staging dir, region files are always
     *  re-copied and verified (heals torn copies staged by older versions); a sibling marker file
     *  records that the one-time verification is done.
     *
     *  Mods such as Lootr write a temp file and rename it over the real one, even while saving is
     *  paused. If a temp file or a vanishing file is seen, the world is walked again (up to
     *  [MAX_PASSES]) so the renamed file is not left old or missing in the copy. */
    fun mirror(world: Path, staging: Path): MirrorStats {
        Files.createDirectories(staging)
        val marker = staging.resolveSibling(staging.fileName.toString() + VERIFIED_MARKER_SUFFIX)
        val verifyAll = !Files.exists(marker)
        val warnings = ArrayList<String>()

        val worldDirs = HashSet<Path>()
        val worldFiles = HashSet<Path>()

        var copied = 0
        var deleted = 0
        var unchanged = 0
        var bytesCopied = 0L

        for (pass in 1..MAX_PASSES) {
            worldDirs.clear()
            worldFiles.clear()
            var renaming = false
            var sameCount = 0

            fun visit(src: Path) {
                if (src == world) return
                val rel = world.relativize(src)
                if (Files.isDirectory(src)) {
                    worldDirs.add(rel)
                    val dstDir = staging.resolve(rel)
                    if (Files.isRegularFile(dstDir)) {
                        Files.delete(dstDir)
                        deleted++
                    }
                    Files.createDirectories(dstDir)
                    return
                }
                if (WorldScanner.isTransientName(src.fileName.toString())) {
                    if (isFresh(src)) renaming = true
                    return
                }
                if (!Files.isRegularFile(src)) {
                    if (Files.notExists(src)) renaming = true
                    return
                }
                if (src.fileName.toString() == "session.lock") return

                val dst = staging.resolve(rel)
                val (srcSize, srcMtime) = try {
                    Files.size(src) to Files.getLastModifiedTime(src)
                } catch (_: NoSuchFileException) {
                    renaming = true
                    return
                }
                if (Files.isDirectory(dst)) {
                    AtomicFiles.deleteRecursively(dst)
                }

                val same = Files.isRegularFile(dst) &&
                    Files.size(dst) == srcSize &&
                    // Millisecond precision: a copy keeps fewer timestamp digits on some filesystems
                    // (Linux stores microseconds), and exact equality would recopy every file each time.
                    Files.getLastModifiedTime(dst).toMillis() == srcMtime.toMillis()

                if (same && !(verifyAll && pass == 1 && ChunkPosCheck.kindOf(rel) != null)) {
                    sameCount++
                } else {
                    try {
                        bytesCopied += copyStable(src, dst, rel, warnings)
                    } catch (_: NoSuchFileException) {
                        renaming = true
                        Files.deleteIfExists(dst)
                        return
                    }
                    copied++
                }
                worldFiles.add(rel)
            }

            // Not Files.walk: it throws if a file is renamed between listing its folder and reading it.
            Files.walkFileTree(world, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (WorldScanner.isVoxy(world.relativize(dir).toString())) return FileVisitResult.SKIP_SUBTREE
                    visit(dir)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    visit(file)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    if (exc !is NoSuchFileException) throw exc
                    renaming = true
                    return FileVisitResult.CONTINUE
                }
            })

            // Later passes see the files of the first one as unchanged: count them only once.
            if (pass == 1) unchanged = sameCount
            if (!renaming) break
            if (pass < MAX_PASSES) Thread.sleep(PASS_DELAY_MILLIS)
        }

        val toDelete = Files.walk(staging).use { stream ->
            stream.filter { it != staging }
                .sorted(Comparator.reverseOrder())
                .collect(Collectors.toList())
        }
        for (dst in toDelete) {
            val rel = staging.relativize(dst)
            if (Files.isDirectory(dst)) {
                if (rel !in worldDirs) {
                    Files.deleteIfExists(dst)
                }
            } else {
                if (rel !in worldFiles) {
                    if (Files.deleteIfExists(dst)) {
                        deleted++
                    }
                }
            }
        }

        if (verifyAll) {
            marker.writeText("1")
        }

        return MirrorStats(
            copied = copied,
            deleted = deleted,
            unchanged = unchanged,
            bytesCopied = bytesCopied,
            warnings = warnings,
        )
    }

    private fun isFresh(file: Path): Boolean = try {
        System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < TRANSIENT_FRESH_MILLIS
    } catch (_: NoSuchFileException) {
        true // renamed just now
    }

    /** B53: copies [src] to [dst] so that torn region files are never accepted. Returns bytes copied. */
    private fun copyStable(src: Path, dst: Path, rel: Path, warnings: MutableList<String>): Long {
        val kind = ChunkPosCheck.kindOf(rel)
        var lastProblems: List<String>? = null
        for (attempt in 1..MAX_COPY_ATTEMPTS) {
            // Or what is written right after the copy could have the same time, and would never be copied.
            FileTimes.millisUntilSure(Files.getLastModifiedTime(src)).let { if (it > 0) Thread.sleep(it) }
            val beforeSize = Files.size(src)
            val beforeMtime = Files.getLastModifiedTime(src)
            dst.parent?.let { Files.createDirectories(it) }
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING) // NO COPY_ATTRIBUTES
            Files.setLastModifiedTime(dst, beforeMtime) // the mtime of the content we started from
            afterCopyHook?.invoke(src, attempt)
            val stable = Files.size(src) == beforeSize &&
                Files.getLastModifiedTime(src).toMillis() == beforeMtime.toMillis() &&
                Files.size(dst) == beforeSize
            val problems = if (kind != null) ChunkPosCheck.problems(dst, kind) else emptyList()
            if (stable && problems.isEmpty()) return beforeSize
            if (stable && problems.isNotEmpty() && problems == lastProblems) {
                // The world file itself is like this (two identical stable copies): upload it as it is, but say so.
                warnings.add("$rel: ${problems.size} misplaced/corrupt chunk(s) in the world itself: ${problems.take(3)}")
                return beforeSize
            }
            lastProblems = if (stable) problems else null
            Thread.sleep(100L * attempt)
        }
        // Make sure an incomplete copy can never look current next time.
        Files.deleteIfExists(dst)
        throw SlowDiskException(
            SlowDiskException.Stage.COPY, 0L,
            "World file kept changing while copying: $rel (Minecraft was still writing it; slow disk?)",
        )
    }
}
