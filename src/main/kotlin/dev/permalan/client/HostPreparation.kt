// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.p2p.P2pHost
import dev.permalan.PermaLan
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

/**
 * The P2P side of the world this PC is about to host, started while that world still downloads and loads: the waiting
 * players then find a complete route as soon as it opens. At most one is waiting to be used; [discard] ends it when the
 * world does not open after all.
 */
internal class HostPreparation(private val cloudId: String, private val host: P2pHost) {
    private val ready = CompletableFuture<Boolean>()

    /** Blocks until the preparation ends. The host to open, or null when it failed and a new one is needed. */
    fun await(): P2pHost? = if (ready.join()) host else null

    /** Does nothing once the hosting session took this preparation: the host is the session's from then on. */
    fun discard() {
        if (waiting.compareAndSet(this, null)) stop()
    }

    /** Leaving the relay and the router can take a moment: never on the caller's thread. */
    private fun stop() {
        Thread({ host.stop() }, "PermaLAN-P2PDiscard").apply { isDaemon = true }.start()
    }

    private fun run() {
        val startNanos = System.nanoTime()
        val ok = try {
            host.prepare()
        } catch (e: Throwable) {
            // Errors too: whatever happens here, the opening world must not wait for it forever.
            PermaLan.LOG.warn("Failed to prepare the P2P host: {}", e.toString())
            false
        }
        try {
            if (ok) {
                PermaLan.LOG.info("P2P host prepared in {} ms", (System.nanoTime() - startNanos) / 1_000_000)
            } else {
                host.stop()
            }
        } finally {
            ready.complete(ok)
        }
    }

    companion object {
        private val waiting = AtomicReference<HostPreparation?>()

        fun begin(cloudId: String, host: P2pHost): HostPreparation {
            val preparation = HostPreparation(cloudId, host)
            waiting.getAndSet(preparation)?.stop()
            Thread({ preparation.run() }, "PermaLAN-P2PPrepare").apply { isDaemon = true }.start()
            return preparation
        }

        /** Hands over the preparation for [cloudId], if there is one. One for another world is discarded. */
        fun take(cloudId: String): HostPreparation? {
            val preparation = waiting.getAndSet(null) ?: return null
            if (preparation.cloudId == cloudId) return preparation
            preparation.stop()
            return null
        }
    }
}
