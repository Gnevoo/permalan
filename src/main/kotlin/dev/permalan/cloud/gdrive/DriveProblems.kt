// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import dev.permalan.PermaLan
import java.util.Collections
import java.util.WeakHashMap

/** Recognises PermaLAN's Google Drive broker failures anywhere in an exception's cause chain. */
object DriveProblems {
    private const val MAX_DEPTH = 10

    /** Exceptions already logged, so the same occurrence reports its WARN only once. */
    private val logged: MutableSet<DriveAuthException> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<DriveAuthException, Boolean>()),
    )

    /** The Drive broker failure in [e] or its causes, or null. */
    fun failureOf(e: Throwable?): DriveFailure? {
        var current = e
        var depth = 0
        while (current != null && depth < MAX_DEPTH) {
            if (current is DriveAuthException) {
                if (current.failure == DriveFailure.BROKER_DOWN && logged.add(current)) {
                    PermaLan.LOG.warn("Google Drive sign-in service unreachable ({})", current.code)
                }
                return current.failure
            }
            current = current.cause
            depth++
        }
        return null
    }

    fun isBrokerDown(e: Throwable?): Boolean = failureOf(e) == DriveFailure.BROKER_DOWN
}
