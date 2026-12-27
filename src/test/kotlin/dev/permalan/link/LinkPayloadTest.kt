// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.link

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinkPayloadTest {

    private fun roundTrip(data: ByteArray): ByteArray {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        LinkPayload(data).write(buf)
        val out = LinkPayload.read(buf)
        assertEquals(0, buf.readableBytes(), "the payload consumes the whole buffer")
        return out.data
    }

    private fun assertRoundTrip(data: ByteArray) {
        val out = roundTrip(data)
        assertEquals(data.size, out.size)
        assertTrue(data.contentEquals(out), "round-trip keeps every byte")
    }

    @Test
    fun `round-trips an empty payload`() {
        assertRoundTrip(ByteArray(0))
    }

    @Test
    fun `round-trips a single byte`() {
        assertRoundTrip(byteArrayOf(0x2A))
    }

    @Test
    fun `round-trips a maximum sized payload`() {
        assertRoundTrip(ByteArray(LinkPayload.MAX_BYTES) { (it % 251).toByte() })
    }

    @Test
    fun `rejects a buffer announcing more than MAX_BYTES`() {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        buf.writeVarInt(LinkPayload.MAX_BYTES + 1)
        buf.writeByte(0)
        assertFailsWith<Exception> { LinkPayload.read(buf) }
    }
}
