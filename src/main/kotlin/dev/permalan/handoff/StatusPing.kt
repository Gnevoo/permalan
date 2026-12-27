// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Asks a Minecraft server for its status, as the server list does. A tunnel accepts connections with nobody behind it. */
object StatusPing {
    private const val TIMEOUT_MILLIS = 1_000

    // Length, packet 0, protocol 0, host "x", port, next state 1 (status); then length, packet 0.
    private val REQUEST = byteArrayOf(7, 0, 0, 1, 'x'.code.toByte(), 0x63, 0xDD.toByte(), 1, 1, 0)

    fun answers(host: String, port: Int): Boolean = try {
        Socket().use { s ->
            s.tcpNoDelay = true
            s.soTimeout = TIMEOUT_MILLIS
            s.connect(InetSocketAddress(host, port), TIMEOUT_MILLIS)
            s.getOutputStream().write(REQUEST)
            s.getInputStream().read() > 0
        }
    } catch (_: IOException) {
        false
    }
}
