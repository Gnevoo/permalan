// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WireTest {

    private fun written(write: (ByteOut) -> Unit): ByteArray {
        val out = ByteOut()
        write(out)
        return out.toByteArray()
    }

    @Test
    fun `varint round trips edge values`() {
        for (v in listOf(0, 1, 127, 128, 0x3FFF, 0x4000, 0x1FFFFF, -1, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val data = written { it.varInt(v) }
            assertTrue(data.size in 1..5, "varint of $v took ${data.size} bytes")
            assertEquals(v, ByteIn(data).varInt(), "varint $v")
        }
    }

    @Test
    fun `varlong round trips edge values`() {
        for (v in listOf(0L, 1L, -1L, 127L, 128L, Long.MAX_VALUE, Long.MIN_VALUE, 1L shl 63, -1L shl 56)) {
            val data = written { it.varLong(v) }
            assertTrue(data.size in 1..10, "varlong of $v took ${data.size} bytes")
            assertEquals(v, ByteIn(data).varLong(), "varlong $v")
        }
    }

    @Test
    fun `zig round trips edge values`() {
        for (v in listOf(0, -1, 1, Int.MAX_VALUE, Int.MIN_VALUE, -2, 123456)) {
            assertEquals(v, ByteIn(written { it.zig(v) }).zig(), "zig $v")
        }
    }

    @Test
    fun `zig of -1 is varint 1`() {
        assertContentEquals(written { it.varInt(1) }, written { it.zig(-1) })
    }

    @Test
    fun `long8 round trips edge values big endian`() {
        for (v in listOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x0123456789ABCDEFL)) {
            assertEquals(v, ByteIn(written { it.long8(v) }).long8(), "long8 $v")
        }
        assertContentEquals(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1), written { it.long8(1L) })
    }

    @Test
    fun `u8 round trips and masks to unsigned`() {
        assertEquals(255, ByteIn(written { it.u8(255) }).u8())
        assertEquals(0, ByteIn(written { it.u8(0) }).u8())
    }

    @Test
    fun `utf round trips empty ascii and non-ascii strings`() {
        for (s in listOf("", "hello", "héllo — 世界 \uD83D\uDE00", "\u0000\u0001")) {
            assertEquals(s, ByteIn(written { it.utf(s) }).utf(), "utf '$s'")
        }
        val big = "a".repeat(40000)
        assertEquals(big, ByteIn(written { it.utf(big) }).utf(40000))
    }

    @Test
    fun `bytes round trips empty and non-empty`() {
        assertContentEquals(byteArrayOf(1, 2, 3), ByteIn(written { it.bytes(byteArrayOf(1, 2, 3)) }).bytes())
        assertContentEquals(ByteArray(0), ByteIn(written { it.bytes(ByteArray(0)) }).bytes())
        val big = ByteArray(70000) { it.toByte() }
        assertContentEquals(big, ByteIn(written { it.bytes(big) }).bytes())
    }

    @Test
    fun `take and rest read fixed ranges`() {
        val data = written { it.u8(1).varInt(2).raw(byteArrayOf(9, 8, 7)) }
        val ins = ByteIn(data)
        ins.u8()
        assertEquals(2, ins.varInt())
        assertContentEquals(byteArrayOf(9), ins.take(1))
        assertContentEquals(byteArrayOf(8, 7), ins.rest())
        assertEquals(0, ins.remaining)
    }

    @Test
    fun `every truncation throws wire exception`() {
        val data = written {
            it.u8(0x7F)
                .varInt(1)
                .varInt(-1)
                .varInt(Int.MIN_VALUE)
                .varLong(-1L)
                .varLong(Long.MIN_VALUE)
                .zig(Int.MIN_VALUE)
                .zig(123456)
                .long8(Long.MIN_VALUE)
                .long8(0x0123456789ABCDEFL)
                .utf("héllo — 世界 \uD83D\uDE00")
                .utf("x")
                .bytes(byteArrayOf(1, 2, 3))
                .bytes(ByteArray(0))
        }
        for (len in 0 until data.size) {
            assertFailsWith<WireException>("accepted truncation at $len bytes") {
                readAll(ByteIn(data.copyOf(len)))
            }
        }
        readAll(ByteIn(data))
    }

    private fun readAll(ins: ByteIn) {
        ins.u8()
        ins.varInt()
        ins.varInt()
        ins.varInt()
        ins.varLong()
        ins.varLong()
        ins.zig()
        ins.zig()
        ins.long8()
        ins.long8()
        ins.utf()
        ins.utf()
        ins.bytes()
        ins.bytes()
    }

    @Test
    fun `over-long varints throw`() {
        // 6 continuation bytes is one too many for a 32-bit varint
        assertFailsWith<WireException> { ByteIn(ByteArray(6) { 0x80.toByte() }).varInt() }
        // a 5th byte carrying bits above 31 is over-long too
        assertFailsWith<WireException> {
            ByteIn(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10)).varInt()
        }
        // 11 continuation bytes is one too many for a 64-bit varlong
        assertFailsWith<WireException> { ByteIn(ByteArray(11) { 0x80.toByte() }).varLong() }
        // a 10th byte carrying bits above 63 is over-long too
        val ten = ByteArray(10) { 0x80.toByte() }
        ten[9] = 0x02
        assertFailsWith<WireException> { ByteIn(ten).varLong() }
        // the allowed maxima still decode: 0xFFFFFFFF and 0xFFFFFFFFFFFFFFFF
        assertEquals(
            -1,
            ByteIn(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F)).varInt(),
        )
        assertEquals(-1L, ByteIn(ByteArray(10) { 0xFF.toByte() }.also { it[9] = 0x01 }).varLong())
        assertEquals(0x40000000, ByteIn(written { it.varInt(0x40000000) }).varInt())
    }

    @Test
    fun `huge declared length throws without allocating`() {
        val huge = written { it.varInt(1 shl 30) }
        assertFailsWith<WireException> { ByteIn(huge).bytes() }
        assertFailsWith<WireException> { ByteIn(huge).utf() }
        assertFailsWith<WireException> { ByteIn(huge).take(1 shl 30) }
        // a varint that never terminates
        assertFailsWith<WireException> { ByteIn(ByteArray(5) { 0x80.toByte() } + byteArrayOf(0x7F)).bytes() }
    }

    @Test
    fun `reads past the end throw for every method`() {
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).u8() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).varInt() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).varLong() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).zig() }
        assertFailsWith<WireException> { ByteIn(ByteArray(7)).long8() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).utf() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).bytes() }
        assertFailsWith<WireException> { ByteIn(ByteArray(0)).take(1) }
    }

    @Test
    fun `utf rejects lengths above its maximum or above remaining`() {
        val data = written { it.utf("hello") }
        assertFailsWith<WireException> { ByteIn(data).utf(4) }
        val lying = byteArrayOf(9) + data.copyOfRange(1, data.size)
        assertFailsWith<WireException> { ByteIn(lying).utf(100) }
    }

    @Test
    fun `input window reads only its slice`() {
        val data = written { it.varInt(1).varInt(2).varInt(3) }
        val middle = ByteIn(data, from = 1, end = data.size - 1)
        assertEquals(1, middle.remaining)
        assertEquals(2, middle.varInt())
        assertFailsWith<WireException> { ByteIn(data, from = -1) }
        assertFailsWith<WireException> { ByteIn(data, from = 2, end = 1) }
    }

    @Test
    fun `raw range checks throw on bad ranges`() {
        val out = ByteOut()
        assertFailsWith<WireException> { out.raw(byteArrayOf(1), 0, 2) }
        assertFailsWith<WireException> { out.raw(byteArrayOf(1), 2, 2) }
        assertFailsWith<WireException> { out.raw(byteArrayOf(1), 0, -1) }
        out.raw(byteArrayOf(1, 2, 3), 1, 3)
        assertEquals(2, out.size)
    }

    @Test
    fun `byte out reports size and copies`() {
        val out = ByteOut()
        assertEquals(0, out.size)
        out.u8(1).long8(2L)
        assertEquals(9, out.size)
        out.toByteArray()[0] = 9
        assertEquals(1, ByteIn(out.toByteArray()).u8())
    }
}
