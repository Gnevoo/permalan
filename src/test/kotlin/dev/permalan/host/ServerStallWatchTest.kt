// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerStallWatchTest {

    @Test
    fun `advancing ticks produce no warnings`() {
        var now = 1_000_000L
        var tick = 0
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { tick },
            paused = { false },
            permalanOnServerThread = { null },
            warn = { warnings.add(it) },
            warnAfterMillis = 10_000L,
            clock = { now },
        )

        repeat(30) {
            tick++
            now += 1_000L
            watch.check()
        }

        assertTrue(warnings.isEmpty(), "expected no warnings but got $warnings")
    }

    @Test
    fun `stall without permalan warns once and again on recovery`() {
        var now = 1_000_000L
        var tick = 0
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { tick },
            paused = { false },
            permalanOnServerThread = { null },
            warn = { warnings.add(it) },
            warnAfterMillis = 10_000L,
            clock = { now },
        )

        watch.check()
        repeat(15) {
            now += 1_000L
            watch.check()
        }

        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("has not ticked"), warnings[0])
        assertTrue(warnings[0].contains("PermaLAN was not involved"), warnings[0])

        tick++
        watch.check()

        assertEquals(2, warnings.size)
        assertTrue(warnings[1].contains("stalled for"), warnings[1])
        assertTrue(warnings[1].contains("15 s"), warnings[1])
        assertTrue(warnings[1].contains("not involved"), warnings[1])
    }

    @Test
    fun `stall with permalan reports involvement in both warnings`() {
        var now = 1_000_000L
        var tick = 0
        val permalan: String? = "its world save for the cloud copy"
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { tick },
            paused = { false },
            permalanOnServerThread = { permalan },
            warn = { warnings.add(it) },
            warnAfterMillis = 10_000L,
            clock = { now },
        )

        watch.check()
        repeat(15) {
            now += 1_000L
            watch.check()
        }
        tick++
        watch.check()

        assertEquals(2, warnings.size)
        val expected = "PermaLAN was involved (its world save for the cloud copy)"
        assertTrue(warnings[0].contains(expected), warnings[0])
        assertTrue(warnings[1].contains(expected), warnings[1])
    }

    @Test
    fun `paused server produces no warnings`() {
        var now = 1_000_000L
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { 0 },
            paused = { true },
            permalanOnServerThread = { null },
            warn = { warnings.add(it) },
            warnAfterMillis = 10_000L,
            clock = { now },
        )

        watch.check()
        repeat(30) {
            now += 1_000L
            watch.check()
        }

        assertTrue(warnings.isEmpty(), "expected no warnings but got $warnings")
    }

    @Test
    fun `stall shorter than threshold produces no warnings`() {
        var now = 1_000_000L
        var tick = 0
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { tick },
            paused = { false },
            permalanOnServerThread = { null },
            warn = { warnings.add(it) },
            warnAfterMillis = 10_000L,
            clock = { now },
        )

        watch.check()
        repeat(9) {
            now += 1_000L
            watch.check()
        }
        tick++
        watch.check()

        assertTrue(warnings.isEmpty(), "expected no warnings but got $warnings")
    }

    @Test
    fun `first warning says where the Server thread is stuck`() {
        var now = 0L
        val warnings = mutableListOf<String>()
        val watch = ServerStallWatch(
            tickCount = { 7 },
            paused = { false },
            permalanOnServerThread = { null },
            warn = { warnings.add(it) },
            clock = { now },
            serverThreadFrames = { "RegionFile.write:420 <- IOWorker.runStore:280" },
        )
        repeat(12) {
            watch.check()
            now += 1_000
        }
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].endsWith("; Server thread at RegionFile.write:420 <- IOWorker.runStore:280"), warnings[0])
    }
}
