// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import java.util.concurrent.atomic.AtomicInteger

/** Work in a queue that may no longer be wanted when its turn comes. */
class Skippable(private val work: Runnable) : Runnable {
    private val state = AtomicInteger(WAITING)

    override fun run() {
        if (state.compareAndSet(WAITING, STARTED)) work.run()
    }

    /** True when it had not started: then it never will, and nobody has to wait for it. */
    fun skip(): Boolean = state.compareAndSet(WAITING, SKIPPED) || state.get() == SKIPPED

    private companion object {
        const val WAITING = 0
        const val STARTED = 1
        const val SKIPPED = 2
    }
}
