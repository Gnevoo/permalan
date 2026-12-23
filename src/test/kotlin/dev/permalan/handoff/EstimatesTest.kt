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
