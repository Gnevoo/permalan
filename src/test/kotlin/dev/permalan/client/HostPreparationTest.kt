// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.p2p.P2pHost
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@Timeout(60)
class HostPreparationTest {
    @TempDir
    lateinit var dir: Path

    private val hosts = ArrayList<P2pHost>()
    private val previous = HashMap<String, String?>()

    @BeforeEach
    fun offline() {
        for (name in listOf("hopline.relays", "hopline.ntfy.base")) previous[name] = System.setProperty(name, "")
    }

    @AfterEach
    fun tearDown() {
        hosts.forEach { it.stop() }
        previous.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
    }

    private fun host(cloudId: String) =
        P2pHost(null, cloudId, 0, dir.resolve("p2p-key"), stunServers = emptyList(), includeLoopback = true).also { hosts.add(it) }

    @Test
    fun `the world that opens gets its prepared host, once`() {
        val host = host("world")
        val preparation = HostPreparation.begin("world", host)
        val taken = HostPreparation.take("world")
        assertSame(preparation, taken)
        assertNull(HostPreparation.take("world"))
        // The claim ends after the world took over: the host stays.
        preparation.discard()
        assertSame(host, taken!!.await())
        assertNotNull(host.open(25565))
    }

    @Test
    fun `a start that is cancelled leaves nothing behind`() {
        val host = host("world")
        val preparation = HostPreparation.begin("world", host)
        preparation.discard()
        assertNull(HostPreparation.take("world"))
        preparation.await()
        waitUntilStopped(host)
    }

    @Test
    fun `another world does not get it`() {
        val host = host("world")
        val preparation = HostPreparation.begin("world", host)
        assertNull(HostPreparation.take("other"))
        preparation.await()
        waitUntilStopped(host)
    }

    @Test
    fun `an old claim does not drop the preparation of a new attempt`() {
        val old = HostPreparation.begin("world", host("world"))
        val again = HostPreparation.begin("world", host("world"))
        old.discard()
        assertSame(again, HostPreparation.take("world"))
        assertNotNull(again.await())
    }

    /** Stopping runs on its own thread. A stopped host has no relay health to report. */
    private fun waitUntilStopped(host: P2pHost) {
        while (host.relayHealth() != null) Thread.sleep(20)
        assertNull(host.open(25565))
    }
}
