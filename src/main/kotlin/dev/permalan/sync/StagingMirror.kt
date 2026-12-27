// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.sync.region.ChunkPosCheck
import dev.permalan.util.AtomicFiles
import dev.permalan.util.FileTimes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator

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

    /** Makes `staging` an exact copy of `world` (recursively), copying only files whose size or
     *  lastModifiedTime differ, deleting files/dirs in staging that no longer exist in world.
     *  Skips `session.lock` and `voxy`. Copies with a stable-copy loop (B53) and keeps the source mtime so mtimes
     *  match next time. On the first mirror against a new staging dir, region files are always
     *  re-copied and verified (heals torn copies staged by older versions); a sibling marker file
     *  records that the one-time verification is done. */
    fun mirror(world: Path, staging: Path): MirrorStats {
        Files.createDirectories(staging)
        val marker = staging.resolveSibling(staging.fileName.toString() + VERIFIED_MARKER_SUFFIX)
        val verifyAll = !Files.exists(marker)
        val warnings = ArrayList<String>()

        class Changed(val src: Path, val dst: Path, val rel: Path)

        val changed = ArrayList<Changed>()
        val worldDirs = HashSet<Path>()
        val worldFiles = HashSet<Path>()

        var copied = 0
        var deleted = 0
        var unchanged = 0
        var bytesCopied = 0L

        Files.walk(world).use { stream ->
            stream.forEach { src ->
                if (src == world) return@forEach
                val rel = world.relativize(src)
                if (rel.getName(0).toString() == "voxy") return@forEach
                if (Files.isDirectory(src)) {
                    worldDirs.add(rel)
                    val dstDir = staging.resolve(rel)
                    if (Files.isRegularFile(dstDir)) {
                        Files.delete(dstDir)
                        deleted++
                    }
                    Files.createDirectories(dstDir)
                    return@forEach
                }
                if (!Files.isRegularFile(src)) return@forEach
                if (src.fileName.toString() == "session.lock") return@forEach

                worldFiles.add(rel)
                val dst = staging.resolve(rel)
                if (Files.isDirectory(dst)) {
                    AtomicFiles.deleteRecursively(dst)
                }

                val srcSize = Files.size(src)
                val srcMtime = Files.getLastModifiedTime(src)
                val same = Files.isRegularFile(dst) &&
                    Files.size(dst) == srcSize &&
                    // Millisecond precision: a copy keeps fewer timestamp digits on some filesystems
                    // (Linux stores microseconds), and exact equality would recopy every file each time.
                    Files.getLastModifiedTime(dst).toMillis() == srcMtime.toMillis()

                if (same && !(verifyAll && ChunkPosCheck.kindOf(rel) != null)) {
                    unchanged++
                } else {
                    changed.add(Changed(src, dst, rel))
                }
            }
        }

        // Each region file is read again and looked through once it is copied: that is most of the time it takes.
        Parallel.inOrder(changed, { file ->
            val found = ArrayList<String>()
            copyStable(file.src, file.dst, file.rel, found) to found
        }) { _, (bytes, found) ->
            bytesCopied += bytes
            copied++
            warnings.addAll(found)
        }

        val toDelete = Files.walk(staging).use { stream ->
            stream.filter { it != staging }
                .sorted(Comparator.reverseOrder())
                .toList()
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
            Files.writeString(marker, "1")
        }

        return MirrorStats(
            copied = copied,
            deleted = deleted,
            unchanged = unchanged,
            bytesCopied = bytesCopied,
            warnings = warnings,
        )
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
