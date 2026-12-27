// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SkippableTest {
    @Test
    fun `what was skipped in time never runs`() {
        var runs = 0
        val work = Skippable { runs++ }
        assertTrue(work.skip())
        assertTrue(work.skip())
        work.run()
        assertEquals(0, runs)
    }

    @Test
    fun `what has started has to be waited for`() {
        lateinit var work: Skippable
        var skipped = true
        work = Skippable { skipped = work.skip() }
        work.run()
        assertFalse(skipped)
        assertFalse(work.skip())
    }
}
