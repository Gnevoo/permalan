// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.sync.SlowDiskException
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SyncErrorsTest {

    @Test
    fun `describes common sync errors in plain language`() {
        val socketTimeout = SyncErrors.describe(SocketTimeoutException("Read timed out"))
        assertTrue(socketTimeout.contains("did not answer in time"), socketTimeout)

        val unknownHost = SyncErrors.describe(UnknownHostException("x"))
        assertTrue(unknownHost.contains("No internet"), unknownHost)

        val connect = SyncErrors.describe(ConnectException())
        assertTrue(connect.contains("Could not connect"), connect)

        val timeout = SyncErrors.describe(TimeoutException())
        assertTrue(timeout.isNotBlank(), "expected non-blank timeout description")
        assertNotEquals("TimeoutException", timeout)

        val wrapped = SyncErrors.describe(ExecutionException(SocketTimeoutException("Read timed out")))
        assertEquals(socketTimeout, wrapped)

        val slowDiskMessage = "Saving the world took more than 15 s (slow disk)"
        val slowDisk = SyncErrors.describe(SlowDiskException(SlowDiskException.Stage.SAVE, 15L, slowDiskMessage))
        assertEquals(slowDiskMessage, slowDisk)

        assertEquals("plain", SyncErrors.describe(IOException("plain")))

        assertEquals("Unexpected error (IllegalStateException)", SyncErrors.describe(IllegalStateException()))
    }
}
