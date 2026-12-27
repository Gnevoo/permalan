// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Work on the files of a world, which are independent of each other: hashing and (de)compressing them takes a core each. */
internal object Parallel {
    /** Half of the cores: the game goes on meanwhile. */
    val threads: Int = Integer.getInteger("permalan.sync.threads")?.coerceIn(1, 32)
        ?: (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 6)

    /**
     * [use] gets the results of [work] in the order of [items], on this thread. Only a few are ready at the same time,
     * as each may be a whole region file.
     */
    fun <T, R> inOrder(items: Collection<T>, work: (T) -> R, use: (T, R) -> Unit) {
        if (items.size < 2 || threads == 1) {
            for (item in items) use(item, work(item))
            return
        }
        val number = AtomicInteger(1)
        val pool = Executors.newFixedThreadPool(threads) { r ->
            Thread(r, "PermaLAN-Files-${number.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }
        val running = ArrayDeque<Pair<T, Future<R>>>()
        val left = items.iterator()
        try {
            while (true) {
                while (running.size <= threads && left.hasNext()) {
                    val item = left.next()
                    running.add(item to pool.submit(Callable { work(item) }))
                }
                val (item, result) = running.removeFirstOrNull() ?: break
                use(item, try {
                    result.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                })
            }
        } finally {
            running.forEach { it.second.cancel(true) }
            pool.shutdownNow()
            // After a failure the caller cleans up: nobody may still be writing there.
            pool.awaitTermination(30, TimeUnit.SECONDS)
        }
    }
}
