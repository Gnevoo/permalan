// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.p2p

import dev.hopline.p2p.ClientRequest
import dev.hopline.p2p.Crypto
import dev.hopline.p2p.NtfySignal
import dev.hopline.p2p.P2pSignal
import dev.hopline.p2p.SignalCandidate
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P2pCloudSignalTest {

    private fun sampleRequest() = ClientRequest(
        v = P2pSignal.VERSION,
        id = "client-1",
        eph = P2pSignal.encodeBase64(ByteArray(Crypto.PUBLIC_KEY_SIZE) { 7 }),
        token = P2pSignal.encodeBase64(ByteArray(Crypto.TOKEN_SIZE) { 9 }),
        sid = 12345,
        cands = listOf(
            SignalCandidate("srflx", "203.0.113.10", 41234),
            SignalCandidate("local4", "192.168.1.20", 41234),
        ),
        t = 1_700_000_000_000L,
        name = "Guest",
    )

    @Test
    fun `cloud join request round trips encrypted without exposing addresses`() {
        val key = NtfySignal.key("cloud-1", "host-pub-key")
        val request = sampleRequest()
        val bytes = P2pSignal.encodeCloudRequest(key, request)
        val json = String(bytes, Charsets.UTF_8)
        assertTrue(json.contains("\"enc\""))
        assertTrue(json.contains("\"v\":2"))
        assertTrue(!json.contains("203.0.113.10"))
        assertTrue(!json.contains("192.168.1.20"))
        assertTrue(!json.contains("client-1"))
        assertEquals(request, P2pSignal.decodeCloudRequest(key, bytes))
    }

    @Test
    fun `plaintext cloud join request is rejected`() {
        val plaintext = P2pSignal.encodeRequest(sampleRequest())
        kotlin.test.assertNull(P2pSignal.decodeCloudRequest(NtfySignal.key("cloud-1", "host-pub-key"), plaintext))
    }

    @Test
    fun `encrypted cloud join request with a wrong key is ignored`() {
        val bytes = P2pSignal.encodeCloudRequest(NtfySignal.key("cloud-1", "host-pub-key"), sampleRequest())
        assertNull(P2pSignal.decodeCloudRequest(NtfySignal.key("cloud-1", "other-host-key"), bytes))
        assertNull(P2pSignal.decodeCloudRequest(NtfySignal.key("cloud-2", "host-pub-key"), bytes))
    }
}
