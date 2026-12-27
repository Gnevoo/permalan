// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.permalan.PermaLan
import dev.permalan.cloud.Backends
import dev.permalan.join.WorldPrefetch
import dev.permalan.lease.LeaseJson
import dev.permalan.world.WorldSettingsStore
import java.nio.file.Path
import net.minecraft.client.Minecraft

/**
 * While this player is a guest in a permanent world, brings what changes in it from the cloud to this PC, so there is
 * little left to download when it is this player's turn to host. The host does nothing for it.
 */
object GuestWorldUpdates {
    private const val FIRST_CHECK_MILLIS = 60_000L
    private const val CHECK_MILLIS = 10 * 60_000L

    /** Leaving soon after a check, nothing new is looked for. */
    private const val LAST_CHECK_MILLIS = 2 * 60_000L

    /** 1 MB/s: the game shares the connection. */
    private const val BYTES_PER_SECOND = 1_000_000L
    private const val STOP_MILLIS = 3_000L

    private var worker: Worker? = null

    /** Client thread, every tick. */
    fun onClientTick(mc: Minecraft) {
        val session = ActiveJoin.current()
        val playing = session != null && session.role == ActiveJoin.ROLE_GUEST && mc.level != null && !mc.isLocalServer
        if (!playing && worker == null) return
        synchronized(this) {
            val current = worker
            if (!playing) {
                current?.leave()
                worker = null
            } else if (current == null || current.cloudId != session!!.cloudId) {
                finishing?.cancel()
                current?.cancel()
                val cache = mc.gameDirectory.toPath().resolve("permalan-cache").resolve(session!!.cloudId)
                worker = Worker(session.cloudId, session.accountId, cache).also {
                    finishing = it
                    it.start()
                }
            }
        }
    }

    /** The last one started: it may still be busy after its player has left the world. */
    private var finishing: Worker? = null

    /** Any thread but the client's: the world is about to be downloaded for real, with the same cache. */
    fun stop() {
        val last = synchronized(this) {
            worker = null
            finishing.also { finishing = null }
        } ?: return
        last.cancel()
        last.join(STOP_MILLIS)
    }

    private class Worker(val cloudId: String, private val accountId: String, private val cacheDir: Path) :
        Thread("PermaLAN-GuestUpdates") {
        private val lock = Object()
        private var left = false

        @Volatile
        private var cancelled = false
        private var lastHead: String? = null

        init {
            isDaemon = true
            priority = MIN_PRIORITY
        }

        /** The player is no longer in the world: one last look, and that is all. */
        fun leave() = synchronized(lock) {
            left = true
            lock.notifyAll()
        }

        fun cancel() = synchronized(lock) {
            cancelled = true
            lock.notifyAll()
        }

        override fun run() {
            var checkedAt = 0L
            var wait = FIRST_CHECK_MILLIS
            while (true) {
                val leaving = pause(wait)
                if (cancelled) return
                // Somebody who only looked in does not get a whole world.
                if (leaving && (checkedAt == 0L || System.currentTimeMillis() - checkedAt < LAST_CHECK_MILLIS)) return
                try {
                    check()
                } catch (e: Exception) {
                    if (cancelled) return
                    PermaLan.LOG.warn("Could not update the copy of world {}: {}", cloudId, e.toString())
                }
                if (leaving) return
                checkedAt = System.currentTimeMillis()
                wait = CHECK_MILLIS
            }
        }

        /** Waits [millis] or until the player leaves. Returns whether it has left. */
        private fun pause(millis: Long): Boolean = synchronized(lock) {
            val until = System.nanoTime() + millis * 1_000_000L
            while (!left && !cancelled) {
                val rest = (until - System.nanoTime()) / 1_000_000L
                if (rest <= 0L) break
                lock.wait(rest)
            }
            left
        }

        private fun check() {
            if (!ClientSettings.updateWhilePlaying) return
            val account = PermaLanClient.store.account(accountId) ?: return
            val backend = Backends.forWorld(account, cloudId)
            val head = backend.readSmall("worlds/$cloudId/lease.json")?.let { LeaseJson.fromJson(it.bytes).head } ?: return
            if (head == lastHead) return
            if (!WorldSettingsStore.read(backend, cloudId).first.guestCopies) return
            val startedAt = System.currentTimeMillis()
            val bytes = WorldPrefetch(backend, cloudId, cacheDir, BYTES_PER_SECOND) { cancelled }.run(head)
            lastHead = head
            PermaLan.LOG.info(
                "Copy of world {} updated while playing: {} bytes in {} ms",
                cloudId, bytes, System.currentTimeMillis() - startedAt,
            )
        }
    }
}
