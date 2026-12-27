// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AsyncAtRestTest {
    class Mod {
        companion object {
            @JvmField
            var tickPool: ExecutorService? = null
        }
    }

    @Test
    fun `gives the mod a pool that has ended, and leaves its own alone`() {
        AsyncAtRest.give(Mod::class.java.name)
        assertTrue(Mod.tickPool!!.isShutdown)
        val own = Executors.newSingleThreadExecutor().also { Mod.tickPool = it }
        try {
            AsyncAtRest.give(Mod::class.java.name)
            assertSame(own, Mod.tickPool)
        } finally {
            own.shutdown()
        }
        AsyncAtRest.give("not.here.Mod")
    }
}
