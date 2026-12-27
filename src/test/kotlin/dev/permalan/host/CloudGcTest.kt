// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.Quota
import dev.permalan.sync.ChunkRef
import dev.permalan.sync.ItemRef
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.RegionManifest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CloudGcTest {

    @TempDir
    lateinit var tmp: Path

    private val root = "worlds/world-1"

    private fun uploadPack(backend: LocalFolderBackend, name: String, size: Int): Long {
        val stage = tmp.resolve("pack-stage-$name")
        Files.write(stage, ByteArray(size) { (it and 0xFF).toByte() })
        backend.upload("$root/packs/$name", stage)
        return size.toLong()
    }

    private fun putManifest(backend: LocalFolderBackend, manifest: Manifest) {
        val bytes = ManifestJson.toJson(manifest).toByteArray(Charsets.UTF_8)
        val res = backend.writeIfMatch("$root/manifests/${manifest.generation}.json", bytes, null)
        assertIs<CasResult.Ok>(res)
    }

    private fun ref(pack: String, length: Int = 64) = ItemRef(pack = pack, offset = 0L, length = length, hash = "h-$pack")

    private fun manifest(
        gen: Long,
        createdAtMillis: Long = gen * 1000L,
        files: Map<String, ItemRef> = emptyMap(),
        regions: Map<String, RegionManifest> = emptyMap(),
    ) = Manifest(
        generation = gen,
        parentGeneration = if (gen > 1L) gen - 1L else null,
        createdAtMillis = createdAtMillis,
        files = files,
        regions = regions,
    )

    private fun listNames(backend: LocalFolderBackend, prefix: String): List<String> =
        backend.list(prefix).map { it.path.substringAfterLast('/') }

    @Test
    fun `keeps newest K manifests and deletes unreferenced packs while keeping shared pack`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val s1Only = uploadPack(backend, "p1-only.pack", 100)
        uploadPack(backend, "p1-shared.pack", 250)
        val s2Only = uploadPack(backend, "p2-only.pack", 300)
        uploadPack(backend, "p3.pack", 400)
        uploadPack(backend, "p4.pack", 500)
        uploadPack(backend, "p5.pack", 600)

        val m1 = manifest(
            gen = 1,
            files = mapOf("a.dat" to ref("p1-only.pack"), "shared.dat" to ref("p1-shared.pack")),
        )
        val m2 = manifest(
            gen = 2,
            regions = mapOf("r.0.0.mca" to RegionManifest(mapOf(0 to ChunkRef(1, 2, false, ref("p2-only.pack"))))),
        )
        val m3 = manifest(gen = 3, files = mapOf("f3" to ref("p3.pack")))
        val m4 = manifest(gen = 4, files = mapOf("f4" to ref("p4.pack")))
        val m5 = manifest(
            gen = 5,
            files = mapOf("f5" to ref("p5.pack")),
            regions = mapOf("r.0.0.mca" to RegionManifest(mapOf(1 to ChunkRef(2, 2, false, ref("p1-shared.pack"))))),
        )
        listOf(m1, m2, m3, m4, m5).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m5, keep = 3)

        assertEquals(listOf(5L, 4L, 3L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(2, stats.packsDeleted)
        assertEquals(s1Only + s2Only, stats.bytesFreed)

        assertEquals(listOf("3.json", "4.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(
            listOf("p1-shared.pack", "p3.pack", "p4.pack", "p5.pack"),
            listNames(backend, "$root/packs/"),
        )
    }

    @Test
    fun `keep 1 keeps head and its predecessor`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val s1 = uploadPack(backend, "p1.pack", 111)
        uploadPack(backend, "p2.pack", 222)
        uploadPack(backend, "p3.pack", 333)

        val m1 = manifest(1, files = mapOf("f1" to ref("p1.pack")))
        val m2 = manifest(2, files = mapOf("f2" to ref("p2.pack")))
        val m3 = manifest(3, files = mapOf("f3" to ref("p3.pack")))
        listOf(m1, m2, m3).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m3, keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(s1, stats.bytesFreed)
        assertEquals(listOf("2.json", "3.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p2.pack", "p3.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `aborts and deletes nothing when a kept manifest is unreadable`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 100)
        uploadPack(backend, "p3.pack", 100)
        uploadPack(backend, "p4.pack", 100)
        uploadPack(backend, "p5.pack", 100)

        val m1 = manifest(1, files = mapOf("f1" to ref("p1.pack")))
        val m2 = manifest(2, files = mapOf("f2" to ref("p2.pack")))
        val m3 = manifest(3, files = mapOf("f3" to ref("p3.pack")))
        val m4 = manifest(4, files = mapOf("f4" to ref("p4.pack")))
        val m5 = manifest(5, files = mapOf("f5" to ref("p5.pack")))
        listOf(m1, m2, m3, m4, m5).forEach { putManifest(backend, it) }

        Files.writeString(cloudDir.resolve("$root/manifests/4.json"), "not valid json {{{", Charsets.UTF_8)

        val stats = CloudGc.collect(backend, root, m5, keep = 3)

        assertEquals(GcStats(0, 0, 0L, emptyList()), stats)
        assertEquals(listOf("1.json", "2.json", "3.json", "4.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(
            listOf("p1.pack", "p2.pack", "p3.pack", "p4.pack", "p5.pack"),
            listNames(backend, "$root/packs/"),
        )
    }

    @Test
    fun `orphan pack referenced by no manifest is not deleted`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "orphan.pack", 200)

        val m1 = manifest(1, files = mapOf("f1" to ref("p1.pack")))
        putManifest(backend, m1)

        val stats = CloudGc.collect(backend, root, m1, keep = 1)

        assertEquals(0, stats.manifestsDeleted)
        assertEquals(0, stats.packsDeleted)
        assertEquals(0L, stats.bytesFreed)
        assertEquals(listOf("orphan.pack", "p1.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `pack only referenced by a deleted manifest is deleted`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val sOld = uploadPack(backend, "old.pack", 100)
        uploadPack(backend, "mid.pack", 300)
        uploadPack(backend, "kept.pack", 200)

        val m1 = manifest(1, files = mapOf("f1" to ref("old.pack")))
        val m2 = manifest(2, files = mapOf("f2" to ref("mid.pack")))
        val m3 = manifest(3, files = mapOf("f3" to ref("kept.pack")))
        listOf(m1, m2, m3).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m3, keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(sOld, stats.bytesFreed)
        assertEquals(listOf("kept.pack", "mid.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `pack shared between a deleted and a kept manifest is kept`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val sOld = uploadPack(backend, "old-only.pack", 100)
        uploadPack(backend, "mid.pack", 300)
        uploadPack(backend, "shared.pack", 200)

        val m1 = manifest(1, files = mapOf("f1" to ref("old-only.pack"), "s" to ref("shared.pack")))
        val m2 = manifest(2, files = mapOf("f2" to ref("shared.pack"), "m" to ref("mid.pack")))
        val m3 = manifest(3, files = mapOf("f3" to ref("shared.pack")))
        listOf(m1, m2, m3).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m3, keep = 1)

        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(sOld, stats.bytesFreed)
        assertEquals(listOf("mid.pack", "shared.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `manifest younger than two hours is kept with its packs`() {
        val now = 1_700_000_000_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        uploadPack(backend, "p3.pack", 300)
        uploadPack(backend, "p4.pack", 400)
        uploadPack(backend, "p5.pack", 500)

        val m1 = manifest(1, createdAtMillis = now - 10L * 3_600_000L, files = mapOf("f1" to ref("p1.pack")))
        val m2 = manifest(2, createdAtMillis = now - 10L * 3_600_000L, files = mapOf("f2" to ref("p2.pack")))
        val m3 = manifest(3, createdAtMillis = now - 1L * 3_600_000L, files = mapOf("f3" to ref("p3.pack")))
        val m4 = manifest(4, createdAtMillis = now - 10L * 3_600_000L, files = mapOf("f4" to ref("p4.pack")))
        val m5 = manifest(5, createdAtMillis = now, files = mapOf("f5" to ref("p5.pack")))
        listOf(m1, m2, m3, m4, m5).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m5, keep = 1)

        assertEquals(listOf(5L, 4L, 3L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(2, stats.packsDeleted)
        assertEquals(
            listOf("3.json", "4.json", "5.json"),
            listNames(backend, "$root/manifests/"),
        )
        assertEquals(
            listOf("p3.pack", "p4.pack", "p5.pack"),
            listNames(backend, "$root/packs/"),
        )
    }

    @Test
    fun `history false keeps only newest K and predecessor`() {
        val now = 1_700_000_000_000L
        val hour = 3_600_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        uploadPack(backend, "p3.pack", 300)
        uploadPack(backend, "p4.pack", 400)
        uploadPack(backend, "p5.pack", 500)

        val m1 = manifest(1, createdAtMillis = now - 50L * hour, files = mapOf("f1" to ref("p1.pack")))
        val m2 = manifest(2, createdAtMillis = now - 20L * hour, files = mapOf("f2" to ref("p2.pack")))
        val m3 = manifest(3, createdAtMillis = now - 5L * hour, files = mapOf("f3" to ref("p3.pack")))
        val m4 = manifest(4, createdAtMillis = now - 10L * 60_000L, files = mapOf("f4" to ref("p4.pack")))
        val m5 = manifest(5, createdAtMillis = now, files = mapOf("f5" to ref("p5.pack")))
        listOf(m1, m2, m3, m4, m5).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m5, keep = 2, history = false)

        assertEquals(listOf(5L, 4L), stats.kept)
        assertEquals(3, stats.manifestsDeleted)
        assertEquals(listOf("4.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p4.pack", "p5.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `history keeps newest per hour under 48h and per day under 14 days`() {
        val now = 1_700_000_000_000L
        val hour = 3_600_000L
        val day = 86_400_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        for (i in 1..9) uploadPack(backend, "p$i.pack", i * 100)

        val m1 = manifest(1, createdAtMillis = now - 20L * day, files = mapOf("f1" to ref("p1.pack")))
        val m2 = manifest(2, createdAtMillis = now - 11L * day, files = mapOf("f2" to ref("p2.pack")))
        val m3 = manifest(3, createdAtMillis = now - 100L * hour, files = mapOf("f3" to ref("p3.pack")))
        val m4 = manifest(4, createdAtMillis = now - 50L * hour, files = mapOf("f4" to ref("p4.pack")))
        val m5 = manifest(5, createdAtMillis = now - 26L * hour, files = mapOf("f5" to ref("p5.pack")))
        val m6 = manifest(6, createdAtMillis = now - 20L * hour, files = mapOf("f6" to ref("p6.pack")))
        val m7 = manifest(7, createdAtMillis = now - 5L * hour, files = mapOf("f7" to ref("p7.pack")))
        val m8 = manifest(8, createdAtMillis = now - 10L * 60_000L, files = mapOf("f8" to ref("p8.pack")))
        val m9 = manifest(9, createdAtMillis = now, files = mapOf("f9" to ref("p9.pack")))
        listOf(m1, m2, m3, m4, m5, m6, m7, m8, m9).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m9, keep = 2, history = true)

        assertEquals(listOf(9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(100L, stats.bytesFreed)
        assertEquals(
            listOf("2.json", "3.json", "4.json", "5.json", "6.json", "7.json", "8.json", "9.json"),
            listNames(backend, "$root/manifests/"),
        )
        assertEquals(
            listOf("p2.pack", "p3.pack", "p4.pack", "p5.pack", "p6.pack", "p7.pack", "p8.pack", "p9.pack"),
            listNames(backend, "$root/packs/"),
        )
    }

    @Test
    fun `history keeps only the newest manifest of an hour bucket`() {
        val now = 1_700_000_000_000L
        val hour = 3_600_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        uploadPack(backend, "p5.pack", 500)
        uploadPack(backend, "p6.pack", 600)
        uploadPack(backend, "p7.pack", 700)
        uploadPack(backend, "p8.pack", 800)

        // Gen 5 and gen 6 share the same hour bucket (now - 5h +/-); gen 6 is newer.
        val m5 = manifest(5, createdAtMillis = now - 5L * hour - 500_000L, files = mapOf("f5" to ref("p5.pack")))
        val m6 = manifest(6, createdAtMillis = now - 5L * hour, files = mapOf("f6" to ref("p6.pack")))
        val m7 = manifest(7, createdAtMillis = now - 10L * 60_000L, files = mapOf("f7" to ref("p7.pack")))
        val m8 = manifest(8, createdAtMillis = now, files = mapOf("f8" to ref("p8.pack")))
        listOf(m5, m6, m7, m8).forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, m8, keep = 2, history = true)

        assertEquals(listOf(8L, 7L, 6L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(500L, stats.bytesFreed)
        assertEquals(listOf("6.json", "7.json", "8.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p6.pack", "p7.pack", "p8.pack"), listNames(backend, "$root/packs/"))
    }

    private fun overwriteManifest(cloudDir: Path, gen: Long, json: String) {
        Files.writeString(cloudDir.resolve("$root/manifests/$gen.json"), json, Charsets.UTF_8)
    }

    /** JSON for [m] with every (empty) region turned into `{}`, so Gson yields chunks == null. */
    private fun jsonWithNullChunks(m: Manifest): String {
        val json = ManifestJson.toJson(m)
        val broken = json.replace("{\"chunks\":{}}", "{}")
        check(broken != json) { "expected an empty region in $json" }
        return broken
    }

    @Test
    fun `unreadable non-kept manifest is never deleted and its packs stay`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        val s3 = uploadPack(backend, "p3.pack", 300)
        uploadPack(backend, "p4.pack", 400)
        uploadPack(backend, "p5.pack", 500)

        val ms = (1L..5L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }
        // 1.json parses but lacks files/regions (incomplete); 2.json is not JSON at all.
        overwriteManifest(cloudDir, 1L, "{\"generation\":1}")
        overwriteManifest(cloudDir, 2L, "not valid json {{{")

        val stats = CloudGc.collect(backend, root, ms[4], keep = 1)

        assertEquals(listOf(5L, 4L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(s3, stats.bytesFreed)
        assertEquals(listOf("1.json", "2.json", "4.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p1.pack", "p2.pack", "p4.pack", "p5.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `aborts and deletes nothing when a kept manifest has a malformed region`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)

        (1..4).forEach { uploadPack(backend, "p$it.pack", 100) }
        val ms = (1L..4L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }
        // Gen 3 is the head's predecessor (kept) and has a region whose chunks map is missing.
        val broken = manifest(3, files = mapOf("f3" to ref("p3.pack")), regions = mapOf("r.0.0.mca" to RegionManifest(emptyMap())))
        overwriteManifest(cloudDir, 3L, jsonWithNullChunks(broken))

        val stats = CloudGc.collect(backend, root, ms[3], keep = 1)

        assertEquals(GcStats(0, 0, 0L, emptyList()), stats)
        assertEquals(listOf("1.json", "2.json", "3.json", "4.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p1.pack", "p2.pack", "p3.pack", "p4.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `deleted manifest with a malformed region is still deleted with its file packs`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)

        val s1 = uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        uploadPack(backend, "p3.pack", 300)
        val ms = (1L..3L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }
        val broken = manifest(1, files = mapOf("f1" to ref("p1.pack")), regions = mapOf("r.0.0.mca" to RegionManifest(emptyMap())))
        overwriteManifest(cloudDir, 1L, jsonWithNullChunks(broken))

        val stats = CloudGc.collect(backend, root, ms[2], keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(s1, stats.bytesFreed)
        assertEquals(listOf("2.json", "3.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p2.pack", "p3.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `files in manifests folder that are not generation json are ignored`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        uploadPack(backend, "p3.pack", 300)
        val ms = (1L..3L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }
        val oldJson = ManifestJson.toJson(manifest(1, files = mapOf("f1" to ref("p1.pack")))).toByteArray(Charsets.UTF_8)
        for (name in listOf("head.json", "abc.json", "1.json.tmp", "99999999999999999999.json")) {
            assertIs<CasResult.Ok>(backend.writeIfMatch("$root/manifests/$name", oldJson, null))
        }

        val stats = CloudGc.collect(backend, root, ms[2], keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(
            listOf("1.json.tmp", "2.json", "3.json", "99999999999999999999.json", "abc.json", "head.json").sorted(),
            listNames(backend, "$root/manifests/").sorted(),
        )
        assertEquals(listOf("p2.pack", "p3.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `keep below 1 is treated as 1`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        (1..3).forEach { uploadPack(backend, "p$it.pack", 100) }
        val ms = (1L..3L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }

        // Head is gen 2, so gen 3 is kept only through the newest-K rule with K coerced to 1.
        val stats = CloudGc.collect(backend, root, ms[1], keep = 0)

        assertEquals(listOf(3L, 2L, 1L), stats.kept)
        assertEquals(0, stats.manifestsDeleted)
        assertEquals(0, stats.packsDeleted)
        assertEquals(listOf("1.json", "2.json", "3.json"), listNames(backend, "$root/manifests/"))
    }

    @Test
    fun `newest K counts manifests above the head and an unkept one above the head is deleted`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val sizes = (1..5).map { uploadPack(backend, "p$it.pack", it * 100) }
        val ms = (1L..5L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, ms[2], keep = 1)

        assertEquals(listOf(5L, 3L, 2L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(2, stats.packsDeleted)
        assertEquals(sizes[0] + sizes[3], stats.bytesFreed)
        assertEquals(listOf("2.json", "3.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p2.pack", "p3.pack", "p5.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `head is taken from memory and its cloud copy is never read`() {
        val cloudDir = tmp.resolve("cloud")
        val backend = LocalFolderBackend(cloudDir)

        uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        val s0 = uploadPack(backend, "p0.pack", 50)
        val m1 = manifest(1, files = mapOf("f1" to ref("p1.pack"), "g" to ref("p0.pack")))
        val m2 = manifest(2, files = mapOf("f2" to ref("p2.pack")))
        // The in-memory head references p1.pack (shared with the deleted gen 1).
        val m3 = manifest(3, files = mapOf("f3" to ref("p1.pack")))
        listOf(m1, m2, m3).forEach { putManifest(backend, it) }
        overwriteManifest(cloudDir, 3L, "not valid json {{{")

        val stats = CloudGc.collect(backend, root, m3, keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(1, stats.manifestsDeleted)
        assertEquals(1, stats.packsDeleted)
        assertEquals(s0, stats.bytesFreed)
        assertEquals(listOf("2.json", "3.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p1.pack", "p2.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `head missing from the cloud listing is kept with its predecessor`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val sizes = (1..4).map { uploadPack(backend, "p$it.pack", it * 100) }
        val ms = (1L..3L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }
        val head = manifest(4, files = mapOf("f4" to ref("p4.pack")))

        val stats = CloudGc.collect(backend, root, head, keep = 1)

        assertEquals(listOf(4L, 3L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(2, stats.packsDeleted)
        assertEquals(sizes[0] + sizes[1], stats.bytesFreed)
        assertEquals(listOf("3.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p3.pack", "p4.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `min age boundary is strict - exactly two hours old is deleted`() {
        val now = 1_700_000_000_000L
        val twoHours = 2L * 3_600_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        val sizes = (1..5).map { uploadPack(backend, "p$it.pack", it * 100) }
        val created = listOf(now - twoHours, now - twoHours + 1L, now - 10L * 3_600_000L, now - 10L * 3_600_000L, now)
        val ms = (1L..5L).map { manifest(it, createdAtMillis = created[(it - 1).toInt()], files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, ms[4], keep = 1)

        assertEquals(listOf(5L, 4L, 2L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(sizes[0] + sizes[2], stats.bytesFreed)
        assertEquals(listOf("2.json", "4.json", "5.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p2.pack", "p4.pack", "p5.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `history age limits are strict - exactly 48h gets no hourly and exactly 14d no daily protection`() {
        // now is 800 s into its hour bucket and about 22.2 h into its UTC day bucket.
        val now = 1_700_000_000_000L
        val hour = 3_600_000L
        val day = 86_400_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })

        val sizes = (1..6).map { uploadPack(backend, "p$it.pack", it * 100) }
        val created = listOf(
            now - 14L * day, // gen 1: alone in its day bucket, exactly 14 days old -> deleted
            now - 14L * day + 2L * hour, // gen 2: next day bucket, alone -> kept (daily)
            now - 48L * hour, // gen 3: alone in its hour bucket, exactly 48 h, not newest of its day -> deleted
            now - 47L * hour, // gen 4: same day as gen 3, newer -> kept (hourly and daily)
            now - 10L * 60_000L, // gen 5: head's predecessor
            now, // gen 6: head
        )
        val ms = (1L..6L).map { manifest(it, createdAtMillis = created[(it - 1).toInt()], files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, root, ms[5], keep = 1, history = true)

        assertEquals(listOf(6L, 5L, 4L, 2L), stats.kept)
        assertEquals(2, stats.manifestsDeleted)
        assertEquals(2, stats.packsDeleted)
        assertEquals(sizes[0] + sizes[2], stats.bytesFreed)
        assertEquals(listOf("2.json", "4.json", "5.json", "6.json"), listNames(backend, "$root/manifests/"))
    }

    @Test
    fun `trailing slash on root is ignored`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))

        val s1 = uploadPack(backend, "p1.pack", 100)
        uploadPack(backend, "p2.pack", 200)
        uploadPack(backend, "p3.pack", 300)
        val ms = (1L..3L).map { manifest(it, files = mapOf("f$it" to ref("p$it.pack"))) }
        ms.forEach { putManifest(backend, it) }

        val stats = CloudGc.collect(backend, "$root/", ms[2], keep = 1)

        assertEquals(listOf(3L, 2L), stats.kept)
        assertEquals(s1, stats.bytesFreed)
        assertEquals(listOf("2.json", "3.json"), listNames(backend, "$root/manifests/"))
        assertEquals(listOf("p2.pack", "p3.pack"), listNames(backend, "$root/packs/"))
    }

    @Test
    fun `chooseKeep respects 200 MiB floor and 20 percent threshold`() {
        val mib = 1024L * 1024L
        val gib = 1024L * mib

        // Plenty of space
        assertEquals(3, CloudGc.chooseKeep(Quota(totalBytes = 10L * gib, usedBytes = 1L * gib), 3, 2))
        // Free 100 MiB of 2 GiB (< max(200 MiB, 409.6 MiB)) -> 2
        assertEquals(2, CloudGc.chooseKeep(Quota(totalBytes = 2L * gib, usedBytes = 2L * gib - 100L * mib), 3, 2))
        // Free 300 MiB of 1 GiB (= 29% >= 20% and >= 200 MiB) -> 3
        assertEquals(3, CloudGc.chooseKeep(Quota(totalBytes = 1L * gib, usedBytes = 1L * gib - 300L * mib), 3, 2))
        // Free 150 MiB of 10 GiB (< max(200 MiB, 2 GiB)) -> 2
        assertEquals(2, CloudGc.chooseKeep(Quota(totalBytes = 10L * gib, usedBytes = 10L * gib - 150L * mib), 3, 2))
    }
}
