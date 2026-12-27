// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DropboxConnectorTest {

    @Test
    fun isPlausibleAppKeyValidation() {
        assertTrue(DropboxConnector.isPlausibleAppKey("abcdefghij"))
        assertTrue(DropboxConnector.isPlausibleAppKey("  abc1234567890xy  "))
        assertTrue(DropboxConnector.isPlausibleAppKey("01234567890123456789"))

        assertFalse(DropboxConnector.isPlausibleAppKey(""))
        assertFalse(DropboxConnector.isPlausibleAppKey("short9"))
        assertFalse(DropboxConnector.isPlausibleAppKey("UPPERCASE123456"))
        assertFalse(DropboxConnector.isPlausibleAppKey("bad-key-with-dash"))
        assertFalse(DropboxConnector.isPlausibleAppKey("bad key spaces12"))
        assertFalse(DropboxConnector.isPlausibleAppKey("a".repeat(21)))
    }

    @Test
    fun connectWithBadKeyFailsImmediately() {
        var browserOpened = false
        val connector = DropboxConnector(openBrowser = { browserOpened = true })
        val result = connector.connect("BAD KEY!").get(5, TimeUnit.SECONDS)
        val failed = assertIs<ConnectResult.Failed>(result)
        assertEquals("permalan.setup.error.bad_key", failed.reasonKey)
        assertFalse(browserOpened)
    }

    @Test
    fun connectAndCancelCompletesWithCancelled() {
        val freePort = ServerSocket(0).use { it.localPort }
        val browserOpened = CountDownLatch(1)
        val connector = DropboxConnector(
            openBrowser = { browserOpened.countDown() },
            port = freePort,
            timeoutMillis = 30_000,
        )

        val future = connector.connect("abcdefghij12345")
        // Generous: under a parallel 12-version build the loopback bind and the first SecureRandom (PKCE) can take
        // several seconds. If the connect ended early instead, say how.
        val opened = browserOpened.await(30, TimeUnit.SECONDS)
        assertTrue(opened, "openBrowser should be called (connect finished early: ${if (future.isDone) future.getNow(null) else "no"})")
        connector.cancel()

        val result = future.get(5, TimeUnit.SECONDS)
        val failed = assertIs<ConnectResult.Failed>(result)
        assertEquals("permalan.setup.error.cancelled", failed.reasonKey)
    }
}
