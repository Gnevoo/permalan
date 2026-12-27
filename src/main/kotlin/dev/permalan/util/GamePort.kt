// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import java.io.IOException
import java.net.DatagramSocket
import java.net.ServerSocket
import java.util.concurrent.ThreadLocalRandom

/**
 * The port a world is opened on. Voice chat needs the same number, over UDP, on the computer of every guest, and the
 * ports that systems hand out by themselves (from 32768 or 49152 on) are often taken there by some other program.
 */
object GamePort {
    private const val FIRST = 20_000
    private const val LAST = 32_000

    fun free(): Int {
        repeat(50) {
            val port = ThreadLocalRandom.current().nextInt(FIRST, LAST)
            if (isFree(port)) return port
        }
        return ServerSocket(0).use { it.localPort }
    }

    internal fun isFree(port: Int): Boolean = try {
        ServerSocket(port).close()
        DatagramSocket(port).close()
        true
    } catch (_: IOException) {
        false
    }
}
