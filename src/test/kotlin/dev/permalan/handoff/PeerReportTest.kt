// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PeerReportTest {

    private val report = PeerReport(
        protocol = PeerReport.PROTOCOL,
        modsHash = "abc123",
        cloudAccess = true,
        maxHeapMb = 8192,
        freeHeapMb = 4096,
        cores = 8,
        direct = true,
        noCopies = true,
    )

    @Test
    fun `round trip preserves all fields`() {
        val decoded = PeerReport.decode(report.encode())
        assertEquals(report, decoded)
    }

    @Test
    fun `round trip of a minimal report preserves fields`() {
        val minimal = PeerReport(1, "", false, 0, 0, 0, false)
        assertEquals(minimal, PeerReport.decode(minimal.encode()))
    }

    @Test
    fun `truncated input returns null at every length`() {
        val encoded = report.encode()
        for (len in 0 until encoded.size) {
            assertNull(PeerReport.decode(encoded.copyOf(len)), "accepted truncation at $len bytes")
        }
    }

    @Test
    fun `oversized input returns null`() {
        assertNull(PeerReport.decode(ByteArray(1025)))
    }

    @Test
    fun `exactly 1024 bytes is not rejected as oversized`() {
        val encoded = report.encode()
        val padded = encoded + ByteArray(1024 - encoded.size)
        assertEquals(report, PeerReport.decode(padded))
    }

    @Test
    fun `extra trailing bytes are accepted`() {
        val padded = report.encode() + byteArrayOf(0, 1, 2, 3, 4)
        assertEquals(report, PeerReport.decode(padded))
    }

    @Test
    fun `empty and garbage inputs return null`() {
        assertNull(PeerReport.decode(ByteArray(0)))
        assertNull(PeerReport.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))
        assertNull(PeerReport.decode(ByteArray(64) { it.toByte() }))
    }

    @Test
    fun `negative fields are rejected`() {
        assertNull(PeerReport.decode(report.copy(protocol = -1).encode()))
        assertNull(PeerReport.decode(report.copy(maxHeapMb = -1).encode()))
        assertNull(PeerReport.decode(report.copy(freeHeapMb = -1).encode()))
        assertNull(PeerReport.decode(report.copy(cores = -1).encode()))
    }

    @Test
    fun `modsHash longer than 128 chars is rejected`() {
        assertNull(PeerReport.decode(report.copy(modsHash = "a".repeat(129)).encode()))
    }

    @Test
    fun `modsHash of exactly 128 chars is accepted`() {
        assertNotNull(PeerReport.decode(report.copy(modsHash = "a".repeat(128)).encode()))
    }
}
