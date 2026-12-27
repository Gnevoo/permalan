// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StoredColumnsTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun `reads which columns exist from the headers`() {
        val header = ByteBuffer.allocate(8192)
        header.putInt(4 * (5 * 32 + 3), 0x201) // x 3, z 5 of the region
        Files.write(tmp.resolve("r.-1.2.mca"), header.array())
        Files.write(tmp.resolve("r.0.0.mca"), ByteArray(0)) // just created
        Files.writeString(tmp.resolve("other.txt"), "x")
        val found = HostRecorder.storedColumns(tmp)
        assertEquals(1, found.size)
        assertTrue(found.contains((-29L shl 32) or 69L))
        assertTrue(HostRecorder.storedColumns(tmp.resolve("missing")).isEmpty())
    }

    @Test
    fun `replacing a value does not count twice`() {
        val sender = BlobSender(ByteArray(0))
        repeat(10) { sender.encode("k", ByteArray(100) { i -> (i + it).toByte() }) }
        assertEquals(100L, sender.rememberedBytes)
    }
}
