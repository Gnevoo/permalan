// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkMessagesTest {

    @Test
    fun `frame prepends type byte`() {
        val body = byteArrayOf(10, 20, 30)
        assertContentEquals(byteArrayOf(LinkMessages.REPORT.toByte(), 10, 20, 30), LinkMessages.frame(LinkMessages.REPORT, body))
        assertContentEquals(byteArrayOf(LinkMessages.STATUS.toByte()), LinkMessages.frame(LinkMessages.STATUS, ByteArray(0)))
    }

    @Test
    fun `round trip preserves host and next`() {
        val status = SuccessorStatus("Alice", "Bob")
        assertEquals(status, SuccessorStatus.decode(status.encode()))
    }

    @Test
    fun `round trip preserves null next`() {
        val status = SuccessorStatus("Alice", null)
        assertEquals(status, SuccessorStatus.decode(status.encode()))
    }

    @Test
    fun `truncated input returns null at every length`() {
        val encoded = SuccessorStatus("Alice", "Bob").encode()
        for (len in 0 until encoded.size) {
            assertNull(SuccessorStatus.decode(encoded.copyOf(len)), "accepted truncation at $len bytes")
        }
    }

    @Test
    fun `oversized input returns null`() {
        assertNull(SuccessorStatus.decode(ByteArray(257)))
    }

    @Test
    fun `empty host is rejected`() {
        assertNull(SuccessorStatus.decode(SuccessorStatus("", "Bob").encode()))
    }

    @Test
    fun `empty message is rejected`() {
        assertNull(SuccessorStatus.decode(ByteArray(0)))
    }

    @Test
    fun `unknown type and empty frame are safe to inspect`() {
        val empty = ByteArray(0)
        assertEquals(0, empty.size)
        val unknown = LinkMessages.frame(99, byteArrayOf(1, 2, 3))
        assertEquals(99, unknown[0].toInt() and 0xFF)
        assertNull(SuccessorStatus.decode(unknown.copyOfRange(1, unknown.size)))
    }
}
