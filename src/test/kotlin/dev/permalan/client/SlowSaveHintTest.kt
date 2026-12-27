// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlowSaveHintTest {

    private val second = 1_000_000_000L

    @AfterEach
    fun cleanUp() = SlowSaveHint.end()

    @Test
    fun `nothing shows while no hosted world is stopping`() {
        assertNull(SlowSaveHint.secondsToShow(123 * second))
    }

    @Test
    fun `the hint waits for the delay, then counts whole seconds`() {
        val start = 5_000 * second
        SlowSaveHint.begin(start)
        assertNull(SlowSaveHint.secondsToShow(start))
        assertNull(SlowSaveHint.secondsToShow(start + 9 * second + second / 2))
        assertEquals(SlowSaveHint.DELAY_SECONDS, SlowSaveHint.secondsToShow(start + 10 * second))
        assertEquals(84L, SlowSaveHint.secondsToShow(start + 84 * second + 999_999_999L))
    }

    @Test
    fun `the hint goes away when the server has stopped`() {
        SlowSaveHint.begin(0L)
        assertEquals(30L, SlowSaveHint.secondsToShow(30 * second))
        SlowSaveHint.end()
        assertNull(SlowSaveHint.secondsToShow(31 * second))
    }

    @Test
    fun `a clock reading before the start never shows the hint`() {
        SlowSaveHint.begin(100 * second)
        assertNull(SlowSaveHint.secondsToShow(50 * second))
    }

    @Test
    fun `only vanilla's saving screen title is replaced`() {
        assertTrue(SlowSaveHint.isSavingTitleKey("menu.savingLevel"))
        assertFalse(SlowSaveHint.isSavingTitleKey("permalan.exit.title"))
        assertFalse(SlowSaveHint.isSavingTitleKey("menu.loadingLevel"))
        assertFalse(SlowSaveHint.isSavingTitleKey(null))
    }
}
