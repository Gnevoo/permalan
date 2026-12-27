// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.lease.Holder
import dev.permalan.lease.Transport
import dev.permalan.replica.ByteIn
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HandoffMessagesTest {

    @Test
    fun `offer round trips`() {
        val offer = Offer(7, "cloud-1", "head-abc", "My World")
        assertEquals(offer, Offer.decode(offer.encode()))
    }

    @Test
    fun `next host round trips with zero and three transports`() {
        val none = NextHost(Holder("id-1", "Alex"), emptyList())
        assertEquals(none, NextHost.decode(ByteIn(none.encode())))

        val three = NextHost(
            Holder("id-2", "Sam"),
            listOf(
                Transport("lan", "192.168.1.5:25565"),
                Transport("p2p", "peer-7"),
                Transport("upnp", "5.6.7.8:1"),
            ),
        )
        assertEquals(three, NextHost.decode(ByteIn(three.encode())))
    }

    @Test
    fun `data and ack frames carry type, session and content`() {
        val body = byteArrayOf(1, 2, 3, 4)
        val data = LinkMessages.data(5, body)
        assertEquals(LinkMessages.DATA, data[0].toInt())
        assertEquals(5, data[1].toInt())
        assertContentEquals(body, data.copyOfRange(2, data.size))

        val ack = LinkMessages.ack(3, 1234L)
        assertEquals(LinkMessages.ACK, ack[0].toInt())
        assertEquals(3, ack[1].toInt())
        assertEquals(1234L, ByteIn(ack.copyOfRange(2, ack.size)).long8())
    }

    @Test
    fun `status ping says no for a closed port`() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        server.close()
        assertFalse(StatusPing.answers("127.0.0.1", port))
    }

    @Test
    fun `status ping says no for a tunnel that accepts and closes at once`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val peer = thread(isDaemon = true) {
                try {
                    server.accept().use { it.close() }
                } catch (_: Exception) {
                }
            }
            try {
                assertFalse(StatusPing.answers("127.0.0.1", server.localPort))
            } finally {
                peer.join(2_000)
            }
        }
    }

    @Test
    fun `status ping says yes when something answers`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val peer = thread(isDaemon = true) {
                try {
                    server.accept().use { s ->
                        val buf = ByteArray(64)
                        if (s.getInputStream().read(buf) > 0) s.getOutputStream().write(byteArrayOf(1, 2, 3))
                    }
                } catch (_: Exception) {
                }
            }
            try {
                assertTrue(StatusPing.answers("127.0.0.1", server.localPort))
            } finally {
                peer.join(2_000)
            }
        }
    }
}
