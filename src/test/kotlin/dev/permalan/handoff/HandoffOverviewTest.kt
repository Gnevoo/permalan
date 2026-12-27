// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HandoffOverviewTest {
    private val full = HandoffOverview(
        host = "Alice", next = "Bob", stage = CopyStage.CATCHING_UP, amount = 12_345, preferred = listOf("Carol", "Bob"),
        guests = listOf(HandoffOverview.Guest("Bob", Fitness.ABLE), HandoffOverview.Guest("Carol", Fitness.MODS)),
    )

    @Test
    fun `everybody sees what the host sees`() {
        assertEquals(full, HandoffOverview.decode(full.encode()))
        for (stage in CopyStage.entries) for (fitness in Fitness.entries) {
            val o = HandoffOverview("A", null, stage, 0, emptyList(), listOf(HandoffOverview.Guest("B", fitness)))
            assertEquals(o, HandoffOverview.decode(o.encode()))
        }
    }

    @Test
    fun `what cannot be read is as if the host said nothing`() {
        val bytes = full.encode()
        for (size in 0 until bytes.size) assertNull(HandoffOverview.decode(bytes.copyOf(size)), "$size bytes")
        assertNull(HandoffOverview.decode(HandoffOverview("A", null, CopyStage.OFF).encode().also { it[3] = 99 })) // a stage of the future
        assertEquals(full, HandoffOverview.decode(bytes + byteArrayOf(1, 2, 3))) // a later version says more
    }

    @Test
    fun `a full server still fits`() {
        val many = List(150) { HandoffOverview.Guest("Player_$it", Fitness.ABLE) }
        val read = HandoffOverview.decode(full.copy(preferred = many.map { it.name }, guests = many).encode())!!
        assertEquals(100, read.guests.size)
        assertEquals(100, read.preferred.size)
    }

    @Test
    fun `every obstacle has something to say, and who has just joined gets a moment`() {
        assertEquals(Fitness.ABLE, Fitness.of(null, justJoined = true))
        assertEquals(Fitness.CHECKING, Fitness.of(Obstacle.NO_REPORT, justJoined = true))
        assertEquals(Fitness.VERSION, Fitness.of(Obstacle.NO_REPORT, justJoined = false))
        assertEquals(Fitness.MEMORY, Fitness.of(Obstacle.MEMORY, justJoined = true))
        assertEquals(Obstacle.entries.size, Obstacle.entries.map { Fitness.of(it, justJoined = true) }.toSet().size)
    }
}
