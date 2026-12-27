// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EstimatesTest {
    @Test
    fun `garbage does not count as memory in use`() {
        var used = 900L
        val memory = MemoryUse { used }
        memory.sample(100_000)
        used = 300; memory.sample(110_000) // collected
        used = 950; memory.sample(129_000)
        assertEquals(300, memory.used)
        used = 960; memory.sample(135_000)
        assertEquals(300, memory.used) // still from the previous half minute
        used = 700; memory.sample(170_000)
        used = 800; memory.sample(201_000)
        assertEquals(700, memory.used)
    }

    @Test
    fun `loading ahead takes what the copy has taken and some room, never more than before`() {
        val mb = 1L shl 20
        val data = EarlyLoad(before = 3_000 * mb)
        assertEquals(1_012 * mb, data.needed(3_500 * mb)) // Cobbleverse and All the Mods 11
        assertEquals(576 * mb, data.needed(3_064 * mb)) // hardly any mods
        assertEquals(1_536 * mb, data.needed(4_200 * mb)) // bigger than any known
        assertEquals(1_536 * mb, data.needed(6_000 * mb))
    }

    @Test
    fun `what fits is what neither the game nor the computer lacks`() {
        val mb = 1L shl 20
        fun fits(used: Long, total: Long, max: Long, free: Long) = fitsInMemory(1_000 * mb, used * mb, total * mb, max * mb) { free * mb }
        assertTrue(fits(used = 4_000, total = 5_000, max = 5_000, free = 0)) // the game has all of it already
        assertFalse(fits(used = 4_001, total = 5_000, max = 5_000, free = 9_000)) // 1 MB is missing
        assertFalse(fits(used = 4_000, total = 4_400, max = 6_000, free = 1_112)) // 600 more, and 512 for the computer
        assertTrue(fits(used = 4_000, total = 4_400, max = 6_000, free = 1_113))
    }

    @Test
    fun `right after the copy has opened its garbage can only make loading ahead wait`() {
        val mb = 1L shl 20
        val data = EarlyLoad(before = 3_000 * mb)
        var used = 4_300 * mb // 800 of it not collected yet
        val memory = MemoryUse { used }
        fun room() = memory.run { sample(1_000_000); fitsInMemory(data.needed(this.used), this.used, 4_700 * mb, 4_700 * mb) { 0 } }
        assertEquals(Long.MAX_VALUE, memory.used) // not a number from before the copy
        assertFalse(room())
        used = 3_500 * mb // a second later
        assertTrue(room())
        used = 4_300 * mb
        assertTrue(room())
    }

    @Test
    fun `without a number to rely on loading ahead takes as much as ever`() {
        val mb = 1L shl 20
        val data = EarlyLoad(before = 3_000 * mb)
        assertEquals(EarlyLoad.MOST_BYTES, data.needed(3_063 * mb))
        assertEquals(EarlyLoad.MOST_BYTES, data.needed(2_500 * mb)) // the game has got smaller
        assertEquals(EarlyLoad.MOST_BYTES, data.needed(Long.MAX_VALUE)) // nothing measured
        assertEquals(EarlyLoad.MOST_BYTES, EarlyLoad(Long.MAX_VALUE).needed(3_500 * mb))
    }

    @Test
    fun `gives up early only when it cannot be done`() {
        assertTrue(CatchUp(25_000).run { possible(0, 1300) && possible(11_000, 1290) })
        assertFalse(CatchUp(25_000).run { possible(0, 1300); possible(13_000, 1200) })
        assertTrue(CatchUp(25_000).run { possible(0, 400); possible(13_000, 200) })
        assertTrue(CatchUp(25_000).run { possible(0, 2); possible(13_000, 54) && possible(20_000, 180) }) // a few new ones are normal
    }

    @Test
    fun `the longer it takes the more may be left for the pause`() {
        assertEquals(0, behindAllowed(0))
        assertEquals(0, behindAllowed(5_000))
        assertEquals(50, behindAllowed(10_000))
        assertEquals(100, behindAllowed(60_000))
    }
}
