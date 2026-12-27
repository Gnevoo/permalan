// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WorldSettleTest {

    @TempDir
    lateinit var tmp: Path

    @Test
    fun `files last written long ago return immediately`() {
        var now = 1_000_000L
        val settle = WorldSettle(
            lastWrite = { WorldSettle.Fingerprint(newestMtimeMillis = now - 10_000L, marker = 1L) },
            clock = { now },
            sleep = { ms -> now += ms },
        )

        assertEquals(0L, settle.await())
    }

    @Test
    fun `waits while io worker keeps writing then settles`() {
        var now = 1_000_000L
        val start = now
        var counter = 0L
        val quiet = WorldSettle.DEFAULT_QUIET_MILLIS
        val poll = WorldSettle.DEFAULT_POLL_MILLIS
        val settle = WorldSettle(
            lastWrite = {
                if (now < start + 5_000L) {
                    WorldSettle.Fingerprint(newestMtimeMillis = now, marker = counter++)
                } else {
                    WorldSettle.Fingerprint(newestMtimeMillis = start + 5_000L, marker = 999L)
                }
            },
            quietMillis = quiet,
            pollMillis = poll,
            clock = { now },
            sleep = { ms -> now += ms },
        )

        val waited = settle.await()

        assertTrue(waited >= 5_000L, "expected >= 5000 but was $waited")
        assertTrue(waited <= 5_000L + quiet + poll, "expected <= ${5_000L + quiet + poll} but was $waited")
    }

    @Test
    fun `never quiet throws SlowDiskException with SETTLE stage`() {
        var now = 1_000_000L
        var counter = 0L
        val settle = WorldSettle(
            lastWrite = { WorldSettle.Fingerprint(newestMtimeMillis = now, marker = counter++) },
            maxMillis = 10_000L,
            clock = { now },
            sleep = { ms -> now += ms },
        )

        val ex = assertFailsWith<SlowDiskException> { settle.await() }

        assertEquals(SlowDiskException.Stage.SETTLE, ex.stage)
        assertTrue(ex.message?.contains("slow disk") == true, "unexpected message: ${ex.message}")
    }

    @Test
    fun `file clock in the future falls back to unchanged quiet window`() {
        var now = 1_000_000L
        val futureMtime = now + 60_000L
        val quiet = WorldSettle.DEFAULT_QUIET_MILLIS
        val poll = WorldSettle.DEFAULT_POLL_MILLIS
        val settle = WorldSettle(
            lastWrite = { WorldSettle.Fingerprint(newestMtimeMillis = futureMtime, marker = 42L) },
            quietMillis = quiet,
            pollMillis = poll,
            clock = { now },
            sleep = { ms -> now += ms },
        )

        val waited = settle.await()

        assertTrue(waited >= quiet, "expected >= $quiet but was $waited")
        assertTrue(waited <= quiet + poll, "expected <= ${quiet + poll} but was $waited")
    }

    @Test
    fun `scan ignores non-world files detects size changes and handles missing dir`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world.resolve("region"))
        Files.createDirectories(world.resolve("entities"))

        val region = world.resolve("region/r.0.0.mca")
        val entities = world.resolve("entities/r.0.0.mca")
        val levelDat = world.resolve("level.dat")
        val notes = world.resolve("notes.txt")

        Files.write(region, byteArrayOf(1, 2, 3))
        Files.write(entities, byteArrayOf(4, 5, 6))
        Files.write(levelDat, byteArrayOf(7, 8))
        Files.write(notes, byteArrayOf(9))

        Files.setLastModifiedTime(region, FileTime.fromMillis(1_000L))
        Files.setLastModifiedTime(entities, FileTime.fromMillis(3_000L))
        Files.setLastModifiedTime(levelDat, FileTime.fromMillis(2_000L))
        Files.setLastModifiedTime(notes, FileTime.fromMillis(9_000L))

        val before = WorldSettle.scan(world)
        assertEquals(3_000L, before.newestMtimeMillis)

        Files.write(region, byteArrayOf(10, 11), StandardOpenOption.APPEND)
        Files.setLastModifiedTime(region, FileTime.fromMillis(1_000L))

        val after = WorldSettle.scan(world)
        assertEquals(3_000L, after.newestMtimeMillis)
        assertNotEquals(before.marker, after.marker)

        assertEquals(WorldSettle.Fingerprint(0L, 0L), WorldSettle.scan(tmp.resolve("missing")))
    }

    @Test
    fun `waits for what is still going to be written, and only for that`() {
        val chunk = java.util.concurrent.CompletableFuture<Void>()
        kotlin.concurrent.thread { Thread.sleep(300); chunk.complete(null) }
        assertTrue(WorldSettle.awaitWritten(listOf(chunk, java.util.concurrent.CompletableFuture.completedFuture(1)), { false }))
        assertTrue(chunk.isDone)

        assertEquals(false, WorldSettle.awaitWritten(emptyList(), { false }), "nothing to go by")
        assertEquals(false, WorldSettle.awaitWritten(listOf(java.util.concurrent.CompletableFuture.failedFuture<Void>(java.io.IOException())), { false }))
        val never = listOf(java.util.concurrent.CompletableFuture<Void>())
        assertFailsWith<java.io.InterruptedIOException> { WorldSettle.awaitWritten(never, { true }) }
        assertEquals(SlowDiskException.Stage.SETTLE, assertFailsWith<SlowDiskException> { WorldSettle.awaitWritten(never, { false }, maxMillis = 0) }.stage)
    }
}
