// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExitSyncTest {

    @Test
    fun `retry publishes the reason and the wait, then clears the wait for the next attempt`() {
        try {
            ExitSync.begin()
            ExitSync.beginAttempt(1, 3)
            assertEquals(1, ExitSync.snapshot().attempt)
            assertEquals(3, ExitSync.snapshot().maxAttempts)
            assertEquals(0L, ExitSync.snapshot().retryAtMillis)

            ExitSync.awaitRetry(1, 3, "disk full", 50_000L)
            val waiting = ExitSync.snapshot()
            assertEquals(1, waiting.attempt)
            assertEquals(3, waiting.maxAttempts)
            assertEquals("disk full", waiting.attemptError)
            assertEquals(50_000L, waiting.retryAtMillis)

            ExitSync.beginAttempt(2, 3)
            val retrying = ExitSync.snapshot()
            assertEquals(2, retrying.attempt)
            assertEquals(0L, retrying.retryAtMillis)
            assertEquals("disk full", retrying.attemptError)
        } finally {
            ExitSync.complete()
            ExitSync.consumeFinished()
        }
        assertEquals(1, ExitSync.snapshot().attempt)
        assertNull(ExitSync.snapshot().attemptError)
    }

    @Test
    fun `a pending retry extends the deadline past the base timeout`() {
        val start = 1_000_000L
        try {
            ExitSync.begin(start)
            ExitSync.beginAttempt(1, 3, start)
            assertEquals(start + ExitSync.TIMEOUT_MILLIS, ExitSync.snapshot().deadlineMillis)

            // Retry at start + 150 s: the wait plus attempt 2's 60 s share push the deadline to start + 210 s.
            ExitSync.awaitRetry(1, 3, "disk full", start + 150_000L)
            assertEquals(start + 210_000L, ExitSync.snapshot().deadlineMillis)
            assertFalse(ExitSync.checkTimeout(start + 180_000L))
            assertFalse(ExitSync.checkTimeout(start + 209_999L))
            assertTrue(ExitSync.checkTimeout(start + 210_000L))
            assertTrue(ExitSync.snapshot().timedOut)
        } finally {
            ExitSync.complete()
            ExitSync.consumeFinished()
        }
    }

    @Test
    fun `attempt 3 keeps its own budget and times out only after its deadline`() {
        val start = 2_000_000L
        try {
            ExitSync.begin(start)
            ExitSync.beginAttempt(1, 3, start)
            ExitSync.awaitRetry(1, 3, "first", start + 60_000L)
            ExitSync.beginAttempt(2, 3, start + 60_000L)
            ExitSync.awaitRetry(2, 3, "second", start + 150_000L)
            // Attempt 3 starts when the retry fires: its 60 s share ends at start + 210 s (past the 180 s base).
            ExitSync.beginAttempt(3, 3, start + 150_000L)
            assertEquals(3, ExitSync.snapshot().attempt)
            assertEquals(start + 210_000L, ExitSync.snapshot().deadlineMillis)
            assertFalse(ExitSync.checkTimeout(start + 209_999L))
            assertTrue(ExitSync.checkTimeout(start + 210_000L))
            assertTrue(ExitSync.snapshot().timedOut)
        } finally {
            ExitSync.complete()
            ExitSync.consumeFinished()
        }
    }

    @Test
    fun `an attempt that starts late still gets its full share`() {
        val start = 3_000_000L
        try {
            ExitSync.begin(start)
            ExitSync.beginAttempt(1, 3, start)
            ExitSync.awaitRetry(1, 3, "first", start + 150_000L)
            // The retry was due at start + 150 s (deadline start + 210 s), but the thread started 5 s late.
            ExitSync.beginAttempt(2, 3, start + 155_000L)
            assertEquals(start + 215_000L, ExitSync.snapshot().deadlineMillis)
        } finally {
            ExitSync.complete()
            ExitSync.consumeFinished()
        }
    }

    @Test
    fun `shortReason keeps the first line and caps its length`() {
        assertEquals("first line", shortReason("  first line  \nsecond line"))
        val long = "x".repeat(100)
        val cut = shortReason(long)
        assertEquals(80, cut.length)
        assertTrue(cut.endsWith("…"))
        assertEquals(60, shortReason(long, 60).length)
        assertEquals("error", shortReason(""))
    }
}
