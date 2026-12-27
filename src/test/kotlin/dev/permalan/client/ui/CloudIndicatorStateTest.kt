// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudIndicatorStateTest {

    @Test
    fun `reset hides a failure`() {
        val state = CloudIndicatorState()
        state.fail("cloud timeout")
        assertTrue(state.snapshot().failed)
        assertEquals("cloud timeout", state.snapshot().reason)

        state.reset()

        assertEquals(CloudIndicatorState.Phase.HIDDEN, state.snapshot().phase)
        assertFalse(state.snapshot().failed)
        assertNull(state.snapshot().reason)
    }

    @Test
    fun `begin replaces a failure`() {
        val state = CloudIndicatorState()
        state.fail("cloud timeout")

        state.begin()

        assertFalse(state.snapshot().failed)
        assertEquals(CloudIndicatorState.Phase.UPLOADING, state.snapshot().phase)
        assertNull(state.snapshot().reason)
    }

    @Test
    fun `done fades to hidden`() {
        val state = CloudIndicatorState()
        state.done(now = 1_000L)
        assertEquals(
            CloudIndicatorState.Phase.DONE,
            state.visible(1_000L + CloudIndicatorState.DONE_HOLD_MS).phase,
        )
        assertEquals(
            CloudIndicatorState.Phase.HIDDEN,
            state.visible(1_000L + CloudIndicatorState.DONE_HOLD_MS + CloudIndicatorState.FADE_MS).phase,
        )
    }
}
