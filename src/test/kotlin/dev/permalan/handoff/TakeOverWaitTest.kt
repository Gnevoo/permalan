// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TakeOverWaitTest {
    private var now = 5_000L
    private val wait = TakeOverWait { now }

    @Test
    fun `a copy that needs longer than the cloud may be silent is waited for`() {
        // All the Mods 11: 90 seconds for the world's data, with a cloud that answers all the time.
        repeat(100) {
            now += 1_000
            wait.cloudAnswered()
            assertFalse(wait.isCloudSilent)
            assertFalse(wait.isTooLong)
        }
    }

    @Test
    fun `a cloud that says nothing is not waited for`() {
        now += 20_000
        wait.cloudAnswered()
        now += TakeOverWait.CLOUD_MILLIS
        assertFalse(wait.isCloudSilent)
        now += 1
        assertTrue(wait.isCloudSilent)
    }

    @Test
    fun `a copy that never gets ready is not waited for either`() {
        now += TakeOverWait.COPY_MILLIS + 1
        wait.cloudAnswered()
        assertTrue(wait.isTooLong)
    }

    @Test
    fun `the world is reserved after a while and again before anybody could think that nobody is there`() {
        assertFalse(wait.shouldReserve)
        now += TakeOverWait.RESERVE_MILLIS + 1
        assertTrue(wait.shouldReserve)
        assertTrue(wait.reserved())
        assertFalse(wait.shouldReserve)
        now += TakeOverWait.RENEW_MILLIS + 1
        assertTrue(wait.shouldReserve)
        assertFalse(wait.reserved())
        assertFalse(wait.shouldReserve)
    }
}
