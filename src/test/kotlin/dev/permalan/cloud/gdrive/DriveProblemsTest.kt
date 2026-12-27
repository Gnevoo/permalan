// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class DriveProblemsTest {

    @Test
    fun findsFailureDirectly() {
        val e = DriveAuthException(DriveFailure.SIGN_IN_AGAIN, "invalid_grant")
        assertEquals(DriveFailure.SIGN_IN_AGAIN, DriveProblems.failureOf(e))
        assertFalse(DriveProblems.isBrokerDown(e))
    }

    @Test
    fun findsFailureThroughNestedCauses() {
        val deep = DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable")
        val nested = IOException("upload failed", IllegalStateException("outer", deep))
        assertEquals(DriveFailure.BROKER_DOWN, DriveProblems.failureOf(nested))
        assertTrue(DriveProblems.isBrokerDown(nested))
    }

    @Test
    fun returnsNullWithoutDriveAuthException() {
        assertNull(DriveProblems.failureOf(null))
        assertNull(DriveProblems.failureOf(IOException("plain", RuntimeException("inner"))))
        assertFalse(DriveProblems.isBrokerDown(RuntimeException("nothing")))
    }

    @Test
    fun stopsAfterTenLevelsAndSurvivesCycles() {
        var reachable: Throwable = DriveAuthException(DriveFailure.BROKER_DOWN, "border")
        repeat(9) { reachable = IOException("level $it", reachable) }
        assertTrue(DriveProblems.isBrokerDown(reachable))

        var tooDeep: Throwable = DriveAuthException(DriveFailure.BROKER_DOWN, "too_deep")
        repeat(11) { tooDeep = IOException("level $it", tooDeep) }
        assertNull(DriveProblems.failureOf(tooDeep))

        val first = RuntimeException("first")
        val second = RuntimeException("second", first)
        first.initCause(second)
        assertNull(DriveProblems.failureOf(first))
    }

    @Test
    fun reportsRateLimitedAndOtherFailures() {
        assertEquals(
            DriveFailure.RATE_LIMITED,
            DriveProblems.failureOf(DriveAuthException(DriveFailure.RATE_LIMITED, "rate")),
        )
        assertEquals(
            DriveFailure.OTHER,
            DriveProblems.failureOf(DriveAuthException(DriveFailure.OTHER, "bad_response")),
        )
        assertFalse(DriveProblems.isBrokerDown(DriveAuthException(DriveFailure.OTHER, "bad_response")))
    }
}
