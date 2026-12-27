// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.sync

import dev.permalan.DevFlags
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.Deflater
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManifestFormatTest {

    @TempDir
    lateinit var tmp: Path

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Independent raw-deflate encoder so the test does not rely on BlobCodec. */
    private fun rawDeflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun compressibleJson(): ByteArray =
        ("{\"entries\":[" + (1..200).joinToString(",") { "{\"id\":$it,\"label\":\"repeated label value $it\"}" } + "]}")
            .toByteArray(Charsets.UTF_8)

    private fun <T> withCompressFlag(value: String?, block: () -> T): T {
        val previous = System.getProperty(DevFlags.COMPRESS_LOOSE)
        if (value == null) {
            System.clearProperty(DevFlags.COMPRESS_LOOSE)
        } else {
            System.setProperty(DevFlags.COMPRESS_LOOSE, value)
        }
        try {
            return block()
        } finally {
            if (previous == null) {
                System.clearProperty(DevFlags.COMPRESS_LOOSE)
            } else {
                System.setProperty(DevFlags.COMPRESS_LOOSE, previous)
            }
        }
    }

    @Test
    fun `materialize inflates deflate loose file`() {
        val original = compressibleJson()
        val stored = rawDeflate(original)
        assertTrue(stored.size < original.size, "test fixture must compress")
        val packsDir = tmp.resolve("packs-deflate")
        val writer = PackWriter(generation = 1, outputDir = packsDir)
        val base = writer.add(stored, sha256Hex(stored))
        writer.close()
        val ref = base.copy(enc = "deflate", contentHash = sha256Hex(original))
        // The pack hash covers the STORED (compressed) bytes, as BlobSource verifies.
        assertTrue(LocalPackStore(packsDir).read(ref).contentEquals(stored))
        val manifest = Manifest(
            formatVersion = 2,
            generation = 1,
            parentGeneration = null,
            createdAtMillis = 10L,
            files = mapOf("data/hello.json" to ref),
            regions = emptyMap(),
        )
        val target = tmp.resolve("out-deflate")
        WorldMaterializer.materialize(manifest, target, LocalPackStore(packsDir))
        assertTrue(Files.readAllBytes(target.resolve("data/hello.json")).contentEquals(original))
    }

    @Test
    fun `unknown blob encoding is rejected`() {
        val blob = "{\"a\":1}".toByteArray(Charsets.UTF_8)
        val packsDir = tmp.resolve("packs-unknown")
        val writer = PackWriter(generation = 1, outputDir = packsDir)
        val base = writer.add(blob, sha256Hex(blob))
        writer.close()
        val ref = base.copy(enc = "lz4", contentHash = sha256Hex(blob))
        val manifest = Manifest(
            formatVersion = 2,
            generation = 1,
            parentGeneration = null,
            createdAtMillis = 1L,
            files = mapOf("data/hello.json" to ref),
            regions = emptyMap(),
        )
        val error = assertFailsWith<IllegalStateException> {
            WorldMaterializer.materialize(manifest, tmp.resolve("out-unknown"), LocalPackStore(packsDir))
        }
        assertTrue(error.message!!.startsWith("Unsupported blob encoding"))
    }

    @Test
    fun `manifest with newer formatVersion throws UnsupportedWorldFormatException`() {
        val manifest = Manifest(
            formatVersion = 3,
            generation = 1,
            parentGeneration = null,
            createdAtMillis = 1L,
            files = emptyMap(),
            regions = emptyMap(),
        )
        val error = assertFailsWith<UnsupportedWorldFormatException> {
            WorldMaterializer.materialize(manifest, tmp.resolve("out-v3"), LocalPackStore(tmp.resolve("packs-v3")))
        }
        assertEquals(3, error.formatVersion)
        assertTrue(error.message!!.contains("Unsupported world format"))
    }

    @Test
    fun `compress flag on stores json deflated and round trips`() {
        withCompressFlag("true") {
            val world = tmp.resolve("world-on")
            Files.createDirectories(world.resolve("data"))
            val json = compressibleJson()
            Files.write(world.resolve("data/hello.json"), json)
            // .dat is excluded by extension even though it would compress well.
            val levelDat = ByteArray(2048) { 1 }
            Files.write(world.resolve("level.dat"), levelDat)
            // Incompressible content (under the 90% rule) stays plaintext.
            val randomJson = Random(5).nextBytes(1024)
            Files.write(world.resolve("data/random.json"), randomJson)
            val packs = tmp.resolve("packs-on")
            val builder = SnapshotBuilder()
            val gen1 = builder.build(world, null, 1, packs, nowMillis = 1000L)
            val m1 = gen1.manifest

            assertEquals(2, m1.formatVersion)
            assertTrue(ManifestJson.toJson(m1).contains("\"formatVersion\":2"))
            val jsonRef = m1.files["data/hello.json"]!!
            assertEquals("deflate", jsonRef.enc)
            assertEquals(sha256Hex(json), jsonRef.contentHash)
            assertTrue(jsonRef.length < json.size)
            val stored = LocalPackStore(packs).read(jsonRef)
            assertEquals(sha256Hex(stored), jsonRef.hash)
            assertFalse(stored.contentEquals(json))

            val datRef = m1.files["level.dat"]!!
            assertNull(datRef.enc)
            assertNull(datRef.contentHash)
            assertEquals(sha256Hex(levelDat), datRef.hash)

            val randomRef = m1.files["data/random.json"]!!
            assertNull(randomRef.enc)
            assertNull(randomRef.contentHash)
            assertEquals(sha256Hex(randomJson), randomRef.hash)

            val target = tmp.resolve("out-on")
            WorldMaterializer.materialize(m1, target, LocalPackStore(packs))
            assertTrue(Files.readAllBytes(target.resolve("data/hello.json")).contentEquals(json))
            assertTrue(Files.readAllBytes(target.resolve("level.dat")).contentEquals(levelDat))
            assertTrue(Files.readAllBytes(target.resolve("data/random.json")).contentEquals(randomJson))

            // Unchanged rebuild: nothing re-uploaded, compressed ref kept.
            val gen2 = builder.build(world, m1, 2, packs, nowMillis = 2000L)
            assertEquals(0, gen2.stats.filesChanged)
            assertEquals(0L, gen2.stats.bytesWritten)
            assertEquals(jsonRef, gen2.manifest.files["data/hello.json"])
            assertEquals(2, gen2.manifest.formatVersion)

            // Switching the flag OFF must not re-upload an unchanged compressed file either.
            withCompressFlag("false") {
                val gen3 = builder.build(world, gen2.manifest, 3, packs, nowMillis = 3000L)
                assertEquals(0, gen3.stats.filesChanged)
                assertEquals(jsonRef, gen3.manifest.files["data/hello.json"])
                assertEquals(2, gen3.manifest.formatVersion)

                // A changed file with the flag off is stored plaintext and the manifest drops to version 1.
                val changed = json + " ".toByteArray(Charsets.UTF_8)
                Files.write(world.resolve("data/hello.json"), changed)
                val gen4 = builder.build(world, gen3.manifest, 4, packs, nowMillis = 4000L)
                assertEquals(1, gen4.stats.filesChanged)
                val changedRef = gen4.manifest.files["data/hello.json"]!!
                assertNull(changedRef.enc)
                assertNull(changedRef.contentHash)
                assertEquals(sha256Hex(changed), changedRef.hash)
                assertEquals(1, gen4.manifest.formatVersion)
                val target4 = tmp.resolve("out-off-changed")
                WorldMaterializer.materialize(gen4.manifest, target4, LocalPackStore(packs))
                assertTrue(Files.readAllBytes(target4.resolve("data/hello.json")).contentEquals(changed))
            }
        }
    }

    @Test
    fun `compress flag off keeps formatVersion 1 and no enc fields`() {
        withCompressFlag("false") {
            val world = tmp.resolve("world-off")
            Files.createDirectories(world.resolve("data"))
            val json = compressibleJson()
            Files.write(world.resolve("data/hello.json"), json)
            val packs = tmp.resolve("packs-off")
            val result = SnapshotBuilder().build(world, null, 1, packs, nowMillis = 1000L)
            val m = result.manifest

            assertEquals(1, m.formatVersion)
            val ref = m.files["data/hello.json"]!!
            assertNull(ref.enc)
            assertNull(ref.contentHash)
            assertEquals(sha256Hex(json), ref.hash)
            assertEquals(json.size, ref.length)
            assertTrue(m.files.values.all { it.enc == null && it.contentHash == null })
            assertTrue(m.regions.values.flatMap { it.chunks.values }.all { it.ref.enc == null && it.ref.contentHash == null })
            val jsonText = ManifestJson.toJson(m)
            assertTrue(!jsonText.contains("\"enc\""))
            assertTrue(!jsonText.contains("contentHash"))

            val target = tmp.resolve("out-off")
            WorldMaterializer.materialize(m, target, LocalPackStore(packs))
            assertTrue(Files.readAllBytes(target.resolve("data/hello.json")).contentEquals(json))
        }
    }
}
