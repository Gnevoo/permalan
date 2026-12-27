// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LeaveReasonTest {
    @Test
    fun `a guest the host sent away does not go back`() {
        for (key in listOf(
            "multiplayer.disconnect.kicked",
            "multiplayer.disconnect.not_whitelisted",
            "multiplayer.disconnect.banned.reason",
            "multiplayer.disconnect.duplicate_login",
            "hopline.auth.failed",
        )) assertTrue(LeaveReason.sentAway(key), key)
    }

    @Test
    fun `a reason written by the host counts as being sent away`() {
        assertTrue(LeaveReason.sentAway(null))
    }

    @Test
    fun `a closed server or a lost connection still leads to the handoff`() {
        for (key in listOf(
            "multiplayer.disconnect.server_shutdown",
            "disconnect.endOfStream",
            "disconnect.timeout",
            "disconnect.genericReason",
            "disconnect.lost",
        )) assertFalse(LeaveReason.sentAway(key), key)
    }
}
