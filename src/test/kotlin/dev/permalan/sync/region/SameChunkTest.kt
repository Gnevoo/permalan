// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync.region

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.DeflaterOutputStream
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SameChunkTest {
    companion object {
        /** A chunk as Minecraft stores it, as far as it matters here. [inner] is a time that belongs to a block. */
        fun chunk(updated: Long, inhabited: Long, blocks: Int = 1, inner: Long = 5, inLevel: Boolean = false): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(bytes)).use { out ->
                fun name(type: Int, name: String) {
                    out.writeByte(type)
                    out.writeUTF(name)
                }
                name(10, "")
                if (inLevel) name(10, "Level")
                name(9, "block_entities")
                out.writeByte(10)
                out.writeInt(1)
                name(4, "LastUpdate")
                out.writeLong(inner)
                name(8, "id")
                out.writeUTF("mod:clock")
                out.writeByte(0)
                name(12, "data")
                out.writeInt(2)
                out.writeLong(1)
                out.writeLong(blocks.toLong())
                name(4, "InhabitedTime")
                out.writeLong(inhabited)
                name(11, "heights")
                out.writeInt(1)
                out.writeInt(7)
                name(4, "LastUpdate")
                out.writeLong(updated)
                name(1, "isLightOn")
                out.writeByte(1)
                if (inLevel) {
                    out.writeByte(0)
                    name(3, "DataVersion")
                    out.writeInt(2586)
                }
                out.writeByte(0)
            }
            return bytes.toByteArray()
        }
    }

    private fun same(a: ByteArray, b: ByteArray, type: Int = 2) = SameChunk.same(a, b, type)

    @Test
    fun `only stored at another time`() {
        assertTrue(same(chunk(100, 50), chunk(100, 50)))
        assertTrue(same(chunk(100, 50), chunk(987_654, 50)))
        assertTrue(same(chunk(100, 50), chunk(987_654, 50 + SameChunk.INHABITED_TICKS)))
        assertTrue(same(chunk(100, 9_000), chunk(987_654, 9_000 - SameChunk.INHABITED_TICKS)))
    }

    @Test
    fun `anything else is a change`() {
        assertFalse(same(chunk(100, 50), chunk(100, 51 + SameChunk.INHABITED_TICKS)))
        assertFalse(same(chunk(100, 50), chunk(100, 50, blocks = 2)))
        assertFalse(same(chunk(100, 50), chunk(200, 50, inner = 6)), "the time inside a block entity is not ours to ignore")
    }

    @Test
    fun `before Minecraft 1_18 the times are inside Level`() {
        fun old(updated: Long, inhabited: Long, blocks: Int = 1, inner: Long = 5) = chunk(updated, inhabited, blocks, inner, inLevel = true)
        assertTrue(same(old(100, 50), old(987_654, 50 + SameChunk.INHABITED_TICKS)))
        assertFalse(same(old(100, 50), old(100, 51 + SameChunk.INHABITED_TICKS)))
        assertFalse(same(old(100, 50), old(200, 50, blocks = 2)))
        assertFalse(same(old(100, 50), old(200, 50, inner = 6)))
    }

    @Test
    fun `in doubt it is a change`() {
        assertFalse(same(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(same(byteArrayOf(9, 0, 0, 1), byteArrayOf(9, 0, 0, 2), type = 3))
        assertFalse(same(chunk(100, 50), chunk(200, 50), type = 4))
    }
}
