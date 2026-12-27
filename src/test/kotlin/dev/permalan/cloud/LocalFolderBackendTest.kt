// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalFolderBackendTest {

    @field:TempDir
    lateinit var root: Path

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun backend(total: Long = 1000L, clock: () -> Long = System::currentTimeMillis) =
        LocalFolderBackend(root, total, clock)

    @Test
    fun createOnlySucceedsOnceThenConflicts() {
        val b = backend()
        val bytes = "hello".toByteArray()
        assertEquals("local", b.id)
        assertNull(b.readSmall("world/lease.json"))

        val first = b.writeIfMatch("world/lease.json", bytes, null)
        assertTrue(first is CasResult.Ok)
        val etag = first.etag
        assertEquals(sha256Hex(bytes), etag)

        val second = b.writeIfMatch("world/lease.json", "other".toByteArray(), null)
        assertEquals(CasResult.Conflict(etag), second)

        val read = b.readSmall("world/lease.json")!!
        assertEquals(etag, read.etag)
        assertContentEquals(bytes, read.bytes)
        assertEquals(Versioned(bytes, etag), read)
    }

    @Test
    fun updateWithStaleEtagConflictsWithCurrentEtag() {
        val b = backend()
        val v1 = "v1".toByteArray()
        val v2 = "v2".toByteArray()
        val etag1 = (b.writeIfMatch("a.json", v1, null) as CasResult.Ok).etag

        val ok = b.writeIfMatch("a.json", v2, etag1)
        assertTrue(ok is CasResult.Ok)
        val etag2 = ok.etag
        assertEquals(sha256Hex(v2), etag2)

        val stale = b.writeIfMatch("a.json", "v3".toByteArray(), etag1)
        assertEquals(CasResult.Conflict(etag2), stale)
        assertContentEquals(v2, b.readSmall("a.json")!!.bytes)

        // second instance on the same root sees the same content/etag
        val b2 = backend()
        assertEquals(etag2, b2.readSmall("a.json")!!.etag)
    }

    @Test
    fun readRangeListDeleteQuotaBasics() {
        val b = backend(total = 1000L, clock = { 42_000L })
        assertEquals(42_000L, b.serverTimeMillis())

        b.writeIfMatch("w/manifest.json", ByteArray(300) { (it % 256).toByte() }, null)
        b.writeIfMatch("w/blobs/ab.bin", "0123456789".toByteArray(), null)
        b.writeIfMatch("other/x.txt", "xyz".toByteArray(), null)

        assertContentEquals("2345".toByteArray(), b.readRange("w/blobs/ab.bin", 2, 4))
        assertContentEquals("789".toByteArray(), b.readRange("w/blobs/ab.bin", 7, 100))
        assertContentEquals(ByteArray(0), b.readRange("w/blobs/ab.bin", 10, 5))
        assertContentEquals(ByteArray(0), b.readRange("w/blobs/ab.bin", 0, 0))

        val wFiles = b.list("w/")
        assertEquals(listOf("w/blobs/ab.bin", "w/manifest.json"), wFiles.map { it.path })
        assertEquals(10L, wFiles.first { it.path == "w/blobs/ab.bin" }.size)
        assertEquals(sha256Hex("0123456789".toByteArray()), wFiles.first { it.path == "w/blobs/ab.bin" }.etag)
        assertEquals(3, b.list("").size)

        val q = b.quota()
        assertEquals(1000L, q.totalBytes)
        assertEquals(300L + 10L + 3L, q.usedBytes)
        assertEquals(1000L - 313L, q.freeBytes)

        val dl = root.resolve("download.bin")
        b.download("w/blobs/ab.bin", dl)
        assertContentEquals("0123456789".toByteArray(), Files.readAllBytes(dl))

        b.delete("w/blobs/ab.bin")
        assertNull(b.readSmall("w/blobs/ab.bin"))
        b.delete("w/blobs/ab.bin") // deleting absent is not an error
        assertEquals(listOf("w/manifest.json"), b.list("w/").map { it.path })
    }

    @Test
    fun uploadStoresFileAndReportsProgress() {
        val b = backend()
        val src = root.resolveSibling(root.fileName.toString() + "-upload-src.tmp")
        try {
            val payload = ByteArray(2048) { (it * 7).toByte() }
            Files.write(src, payload)
            var reported = -1L
            b.upload("w/blobs/up.bin", src) { reported = it }
            assertEquals(2048L, reported)
            assertContentEquals(payload, b.readSmall("w/blobs/up.bin")!!.bytes)
        } finally {
            Files.deleteIfExists(src)
        }
    }
}
