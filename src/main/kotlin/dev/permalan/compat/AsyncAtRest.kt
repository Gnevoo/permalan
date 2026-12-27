// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Async has a pool of threads for the creatures from the moment a server starts until it stops, and does not expect
 * chunks to be worked on before. A copy of somebody else's world has no such moment: there the pool is the one Async
 * would have after its last server has stopped, and so it keeps out of it. It makes a new one for the real server.
 */
object AsyncAtRest {
    private const val POOL = "com.axalotl.async.common.ParallelProcessor"

    fun beforeCopy() = give(POOL)

    internal fun give(name: String) {
        try {
            val field = Class.forName(name).getField("tickPool")
            if (field.get(null) != null) return
            val ended: ExecutorService = Executors.newSingleThreadExecutor()
            ended.shutdown()
            field.set(null, ended)
        } catch (_: ClassNotFoundException) {
            // Without the mod.
        } catch (e: ReflectiveOperationException) {
            PermaLan.LOG.warn("Async may not get on with the copy of the world: {}", e.toString())
        }
    }
}
