// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class BlobCodecTest {

    private val dict = ByteArray(4096) { (it * 31 and 0xFF).toByte() }

    private fun assertOk(result: BlobResult, key: String, value: ByteArray) {
        if (result !is BlobResult.Ok) fail("expected Ok for $key, got $result")
        assertEquals(key, result.key)
        assertContentEquals(value, result.value)
    }

    private fun assertValueEquals(expected: ByteArray, actual: ByteArray?, message: String) {
        assertNotNull(actual, message)
        assertContentEquals(expected, actual, message)
    }

    @Test
    fun `hash64 matches sha-256 prefix and is never zero`() {
        assertEquals(0xE3B0C44298FC1C14uL.toLong(), hash64(ByteArray(0)))
        assertEquals(0xCA978112CA1BBDCAuL.toLong(), hash64(byteArrayOf('a'.code.toByte())))
        val a = ByteArray(1000) { (it * 7).toByte() }
        val b = a.copyOf().also { it[500] = (it[500] + 1).toByte() }
        assertTrue(hash64(a) != hash64(b))
        assertTrue(hash64(a) != 0L && hash64(b) != 0L)
    }

    @Test
    fun `unchanged content encodes to null`() {
        val sender = BlobSender(dict)
        val v = ByteArray(200) { it.toByte() }
        assertNotNull(sender.encode("k", v))
        assertNull(sender.encode("k", v))
        assertNull(sender.encode("k", v.copyOf()))
    }

    @Test
    fun `small change in a 20 KB value encodes to under 400 bytes`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val line = "block 12 34 56 data line with some repeated content to compress well\n"
        val v1 = buildString { repeat(300) { append(line) } }.toByteArray(Charsets.UTF_8)
        assertOk(receiver.decode(assertNotNull(sender.encode("world", v1))), "world", v1)
        val v2 = v1.copyOf()
        v2[19000] = 'X'.code.toByte()
        v2[19500] = 'Y'.code.toByte()
        val m2 = assertNotNull(sender.encode("world", v2))
        assertTrue(m2.size < 400, "diff of a small change took ${m2.size} bytes")
        assertOk(receiver.decode(m2), "world", v2)
        assertOk(receiver.decode(assertNotNull(sender.encode("world", v1))), "world", v1)
    }

    @Test
    fun `values over 32 KB round trip with and without dictionary`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val rnd = Random(7)
        val v1 = ByteArray(100_000) { if (rnd.nextInt(100) < 80) (it % 251).toByte() else rnd.nextInt(256).toByte() }
        assertOk(receiver.decode(assertNotNull(sender.encode("big", v1))), "big", v1)
        val v2 = v1.copyOf().also { it[90_000] = 0x42 }
        assertOk(receiver.decode(assertNotNull(sender.encode("big", v2))), "big", v2)
        assertTrue(sender.rememberedBytes >= 100_000)
    }

    @Test
    fun `empty value round trips`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        assertOk(receiver.decode(assertNotNull(sender.encode("e", ByteArray(0)))), "e", ByteArray(0))
        val v = ByteArray(50) { it.toByte() }
        assertOk(receiver.decode(assertNotNull(sender.encode("e", v))), "e", v)
        assertOk(receiver.decode(assertNotNull(sender.encode("e", ByteArray(0)))), "e", ByteArray(0))
    }

    @Test
    fun `receiver without state asks for full then recovery works through forget`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val v1 = ByteArray(5000) { it.toByte() }
        val v2 = v1.copyOf().also { it[10] = 9 }
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v1))), "k", v1)
        val diff = assertNotNull(sender.encode("k", v2))
        receiver.clear()
        assertTrue(receiver.decode(diff) is BlobResult.NeedFull)
        val last = assertNotNull(sender.forget("k"))
        assertContentEquals(v2, last)
        assertNull(sender.forget("k"))
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v2))), "k", v2)
        val v3 = v2.copyOf().also { it[20] = 7 }
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v3))), "k", v3)
    }

    @Test
    fun `corrupted data yields needfull and keeps the old value`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val v1 = ByteArray(3000) { (it * 3).toByte() }
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v1))), "k", v1)
        val v2 = v1.copyOf().also { it[100] = 5 }
        val msg = assertNotNull(sender.encode("k", v2))
        val corrupt = msg.copyOf()
        corrupt[corrupt.size - 20] = (corrupt[corrupt.size - 20] + 1).toByte()
        assertTrue(receiver.decode(corrupt) is BlobResult.NeedFull, "corrupted stream must fail")
        // the receiver still holds v1: a diff against v1 from a fresh sender decodes
        val third = BlobSender(dict)
        assertOk(receiver.decode(assertNotNull(third.encode("k", v1))), "k", v1)
        val v3 = v1.copyOf().also { it[200] = 6 }
        assertOk(receiver.decode(assertNotNull(third.encode("k", v3))), "k", v3)
        // meanwhile the original sender recovers through forget
        assertNotNull(sender.forget("k"))
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v2))), "k", v2)
    }

    @Test
    fun `eviction never loses a change and always uses the static dictionary`() {
        val sender = BlobSender(dict, memoryLimit = 1000)
        val receiver = BlobReceiver(dict)
        val values = Array(20) { k -> ByteArray(100) { i -> (k * 100 + i).toByte() } }
        values.forEachIndexed { i, v -> assertOk(receiver.decode(assertNotNull(sender.encode("k$i", v))), "k$i", v) }
        assertTrue(sender.rememberedBytes <= 1000, "remembered ${sender.rememberedBytes} bytes")
        // k0 was evicted: re-encoding the identical value must send it again
        val again = assertNotNull(sender.encode("k0", values[0]), "an evicted key must be sent again")
        assertOk(receiver.decode(again), "k0", values[0])
        val changed = values[0].copyOf().also { it[0] = 99 }
        assertOk(receiver.decode(assertNotNull(sender.encode("k0", changed))), "k0", changed)
    }

    @Test
    fun `clear resets the sender`() {
        val sender = BlobSender(dict)
        val v = ByteArray(100) { it.toByte() }
        assertNotNull(sender.encode("k", v))
        assertNull(sender.encode("k", v))
        sender.clear()
        assertEquals(0, sender.rememberedBytes)
        assertNotNull(sender.encode("k", v))
    }

    @Test
    fun `receiver clear resets its dictionary state`() {
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val v1 = ByteArray(2000) { it.toByte() }
        assertOk(receiver.decode(assertNotNull(sender.encode("k", v1))), "k", v1)
        receiver.clear()
        val v2 = v1.copyOf().also { it[5] = 1 }
        assertTrue(receiver.decode(assertNotNull(sender.encode("k", v2))) is BlobResult.NeedFull)
    }

    @Test
    fun `malformed receiver input throws wire exception`() {
        val receiver = BlobReceiver(dict)
        assertFailsWith<WireException> { receiver.decode(ByteArray(0)) }
        assertFailsWith<WireException> { receiver.decode(ByteArray(2) { 7 }) } // key length overruns
        // key but no hashes
        assertFailsWith<WireException> { receiver.decode(ByteOut().utf("k").toByteArray()) }
        // declared raw length above the limit
        val out = ByteOut()
        out.utf("k").long8(1).long8(0).varInt(Int.MAX_VALUE)
        assertFailsWith<WireException> { receiver.decode(out.toByteArray()) }
    }

    @Test
    fun `randomised 2000 updates over 50 keys converge on both sides`() {
        val rnd = Random(42)
        val sender = BlobSender(dict)
        val receiver = BlobReceiver(dict)
        val current = HashMap<String, ByteArray>()
        val decoded = HashMap<String, ByteArray>()
        var sent = 0
        var ok = 0
        repeat(2000) {
            val key = "key-${rnd.nextInt(50)}"
            val prev = current[key]
            val value: ByteArray = if (prev != null && prev.isNotEmpty() && rnd.nextInt(100) < 70) {
                prev.copyOf().also { v ->
                    repeat(1 + rnd.nextInt(20)) { v[rnd.nextInt(v.size)] = rnd.nextInt(256).toByte() }
                }
            } else {
                ByteArray(rnd.nextInt(4000)) { i ->
                    if (rnd.nextInt(100) < 80) (i % 251).toByte() else rnd.nextInt(256).toByte()
                }
            }
            current[key] = value
            val msg = sender.encode(key, value)
            if (msg == null) {
                // unchanged: the receiver must already hold exactly this value
                assertValueEquals(value, decoded[key], "unchanged $key drifted")
            } else {
                sent++
                when (val res = receiver.decode(msg)) {
                    is BlobResult.Ok -> {
                        ok++
                        decoded[res.key] = res.value
                        assertContentEquals(value, res.value, "mismatch for $key")
                    }
                    is BlobResult.NeedFull -> fail("unexpected NeedFull for $key")
                }
            }
        }
        assertEquals(sent, ok)
        assertEquals(50, decoded.size)
        for ((k, v) in current) assertValueEquals(v, decoded[k], "final state of $k")
    }
}
