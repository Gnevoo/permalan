// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.link

import dev.permalan.PermaLan
import net.minecraft.server.level.ServerPlayer

/**
 * Two-way binary message channel between the host (the integrated server) and its guests, over
 * the Minecraft connection on payload id `permalan:link`. Loader entrypoints install [transport]
 * and register the receivers that call [receivedFromGuest] / [receivedFromHost].
 *
 * Threading: handlers may run on the main thread or on the network thread, depending on the
 * loader and Minecraft version (the loader implementations here dispatch received messages with
 * `execute` / `enqueueWork`, so they run on the main thread; Fabric's 1.20.1 path reads the bytes
 * before switching threads). A handler must therefore not assume it is off the main thread; if it
 * needs one, it schedules the work itself.
 *
 * [fromGuest] receives messages sent by a guest (host side, on the server); [fromHost] receives
 * messages sent by the host (guest side, on the client).
 */
object Link {
    interface Transport {
        /** False when that player's client has no PermaLAN link (vanilla, older version): nothing was sent. */
        fun toGuest(player: ServerPlayer, payload: LinkPayload): Boolean

        /** False when the server has no PermaLAN link, or no server is connected. */
        fun toHost(payload: LinkPayload): Boolean
    }

    fun interface GuestHandler {
        fun onMessage(player: ServerPlayer, data: ByteArray)
    }

    fun interface HostHandler {
        fun onMessage(data: ByteArray)
    }

    @JvmField
    @Volatile
    var transport: Transport? = null

    @Volatile
    var fromGuest: GuestHandler? = null

    @Volatile
    var fromHost: HostHandler? = null

    fun toGuest(player: ServerPlayer, data: ByteArray): Boolean {
        require(data.size <= LinkPayload.MAX_BYTES) { "Link message of ${data.size} bytes exceeds ${LinkPayload.MAX_BYTES}" }
        return transport?.toGuest(player, LinkPayload(data)) ?: false
    }

    fun toHost(data: ByteArray): Boolean {
        require(data.size <= LinkPayload.MAX_BYTES) { "Link message of ${data.size} bytes exceeds ${LinkPayload.MAX_BYTES}" }
        return transport?.toHost(LinkPayload(data)) ?: false
    }

    @JvmStatic
    fun receivedFromGuest(player: ServerPlayer, payload: LinkPayload) {
        val handler = fromGuest ?: return
        try {
            handler.onMessage(player, payload.data)
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Link: guest message handler failed ({} bytes)", payload.data.size, t)
        }
    }

    @JvmStatic
    fun receivedFromHost(payload: LinkPayload) {
        val handler = fromHost ?: return
        try {
            handler.onMessage(payload.data)
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Link: host message handler failed ({} bytes)", payload.data.size, t)
        }
    }
}
