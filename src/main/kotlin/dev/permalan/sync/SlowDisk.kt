// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The world could not be saved or copied in time because the disk is slow (1.3.2). Not a cloud
 * failure: the caller waits longer before the next try and tells the player once. [message] is a
 * plain sentence for the log and the status panel.
 */
class SlowDiskException(val stage: Stage, val seconds: Long, message: String) : IOException(message) {
    enum class Stage {
        /** The save task on the Server thread did not finish in time. */
        SAVE,
        /** The previous save task is still running on the Server thread. */
        BUSY,
        /** Minecraft kept writing world files for too long after the save. */
        SETTLE,
        /** A world file kept changing while it was copied. */
        COPY,
    }
}

/**
 * Waits, off the Server thread, until Minecraft has finished writing the world files after a
 * non-flushing save: vanilla hands chunks to its IO worker and returns, and on a slow disk the
 * worker can keep writing for minutes. Settled = no world file changed for [quietMillis]. Polls
 * file times only (no reads), so it adds no disk load worth speaking of.
 */
class WorldSettle(
    private val lastWrite: () -> Fingerprint,
    private val quietMillis: Long = DEFAULT_QUIET_MILLIS,
    private val maxMillis: Long = DEFAULT_MAX_MILLIS,
    private val pollMillis: Long = DEFAULT_POLL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    /** True once the wait is pointless (the server started stopping): throws [java.io.InterruptedIOException]. */
    private val cancelled: () -> Boolean = { false },
) {
    /** Latest modification time and a cheap change marker (sizes) of the world files. */
    data class Fingerprint(val newestMtimeMillis: Long, val marker: Long)

    /** Returns how long it waited; throws [SlowDiskException] (stage SETTLE) after [maxMillis]. */
    fun await(): Long {
        val start = clock()
        var last = lastWrite()
        var unchangedSince = start
        while (true) {
            if (cancelled()) throw java.io.InterruptedIOException("Stopped waiting for the disk: the server is stopping")
            val now = clock()
            // Quiet by the file times, or (when the file clock disagrees with ours) unchanged for the window.
            if (now - last.newestMtimeMillis >= quietMillis || now - unchangedSince >= quietMillis) {
                return now - start
            }
            if (now - start >= maxMillis) {
                val s = (now - start) / 1000
                throw SlowDiskException(
                    SlowDiskException.Stage.SETTLE, s,
                    "Minecraft was still writing the world to disk after $s s (slow disk)",
                )
            }
            val untilQuiet = quietMillis - (now - last.newestMtimeMillis)
            sleep(untilQuiet.coerceIn(1L, pollMillis))
            val next = lastWrite()
            if (next != last) {
                last = next
                unchangedSince = clock()
            }
        }
    }

    companion object {
        const val DEFAULT_QUIET_MILLIS = 1_500L
        const val WRITTEN_QUIET_MILLIS = 200L
        const val DEFAULT_MAX_MILLIS = 120_000L
        const val DEFAULT_POLL_MILLIS = 250L

        /**
         * Waits for [writes], what Minecraft was still going to write when the save ended. False when there is no way
         * to know that: then only the files can tell.
         */
        fun awaitWritten(
            writes: List<CompletableFuture<*>>,
            cancelled: () -> Boolean,
            maxMillis: Long = DEFAULT_MAX_MILLIS,
        ): Boolean {
            if (writes.isEmpty()) return false
            val all = CompletableFuture.allOf(*writes.toTypedArray())
            val start = System.nanoTime()
            while (true) {
                if (cancelled()) throw java.io.InterruptedIOException("Stopped waiting for the disk: the server is stopping")
                try {
                    all.get(DEFAULT_POLL_MILLIS, TimeUnit.MILLISECONDS)
                    return true
                } catch (_: TimeoutException) {
                    val seconds = (System.nanoTime() - start) / 1_000_000_000
                    if (seconds * 1000 >= maxMillis) {
                        throw SlowDiskException(
                            SlowDiskException.Stage.SETTLE, seconds,
                            "Minecraft was still writing the world to disk after $seconds s (slow disk)",
                        )
                    }
                } catch (_: ExecutionException) {
                    return false
                }
            }
        }

        /** Fingerprint of the region-style files (chunks, entities, POI) and level.dat under [world]. */
        fun scan(world: Path): Fingerprint {
            var newest = 0L
            var marker = 0L
            if (!Files.isDirectory(world)) return Fingerprint(0L, 0L)
            Files.walk(world).use { stream ->
                stream.forEach { p ->
                    val name = p.fileName?.toString() ?: return@forEach
                    if (!(name.endsWith(".mca") || name == "level.dat")) return@forEach
                    try {
                        val t = Files.getLastModifiedTime(p).toMillis()
                        val size = Files.size(p)
                        if (t > newest) newest = t
                        marker = marker * 31 + size + t
                    } catch (_: IOException) {
                        // Deleted while walking: the next poll sees the new state.
                    }
                }
            }
            return Fingerprint(newest, marker)
        }
    }
}
