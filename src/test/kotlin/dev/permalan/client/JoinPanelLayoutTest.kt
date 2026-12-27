// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import kotlin.test.Test
import kotlin.test.assertEquals

class JoinPanelLayoutTest {
    @Test
    fun `the panel has the same margin above and below`() {
        for (screen in listOf(240, 300, 360, 540)) {
            val content = 176
            val top = JoinPermaLanScreen.progressPanelTop(screen, content)
            assertEquals(top, screen - (top + content), "screen height $screen")
        }
    }

    @Test
    fun `a panel taller than the screen keeps its title visible`() {
        assertEquals(10, JoinPermaLanScreen.progressPanelTop(200, 260))
    }
}
