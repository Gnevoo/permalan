// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import kotlin.test.Test
import kotlin.test.assertTrue

class DeparturesTest {
    private var nanos = 0L
    private val moments = Departures<String> { nanos }

    @Test
    fun `what is stored late is as old as when it was taken`() {
        moments.leaves("a")
        val flushed = moments.now()
        assertTrue(moments.arrives("a", moments.now()) < flushed)
        assertTrue(moments.arrives("a", moments.now()) > flushed, "nothing is on its way any more")
    }

    @Test
    fun `two of the same come in the order in which they left`() {
        moments.leaves("a")
        val between = moments.now()
        moments.leaves("a")
        val first = moments.arrives("a", moments.now())
        val second = moments.arrives("a", moments.now())
        assertTrue(first < between && between < second)
    }

    @Test
    fun `one that stays leaves the one before it on its way`() {
        moments.leaves("a")
        val later = moments.now()
        moments.leaves("a")
        moments.stays("a")
        assertTrue(moments.arrives("a", moments.now()) < later)
    }

    @Test
    fun `what stays does not leave, and the others do not matter`() {
        moments.leaves("a")
        moments.leaves("b")
        moments.stays("a")
        val later = moments.now()
        assertTrue(moments.arrives("a", moments.now()) > later)
        assertTrue(moments.arrives("b", moments.now()) < later)
    }

    @Test
    fun `one that nobody has ever stored does not make the next one old`() {
        moments.leaves("a")
        val lost = moments.now()
        nanos += Departures.LOST_NANOS + 1
        moments.leaves("a")
        val later = moments.now()
        moments.leaves("a")
        val at = moments.arrives("a", moments.now())
        assertTrue(at in lost + 1..<later)
    }
}
