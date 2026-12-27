// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import dev.permalan.cloud.CasResult
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.Transport
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Live round trip against a real S3-compatible bucket. Runs only when PERMALAN_S3_ENDPOINT,
 * PERMALAN_S3_REGION, PERMALAN_S3_BUCKET, PERMALAN_S3_ACCESS_KEY and PERMALAN_S3_SECRET_KEY are set;
 * otherwise the test is skipped. Writes only under "permalan-livetest/<random>/" and cleans up after itself.
 * Writes a short report to build/s3-live-report.txt.
 */
class S3LiveTest {

    @Test
    fun endToEnd(@TempDir tmp: Path) {
        val endpoint = env("PERMALAN_S3_ENDPOINT")?.trimEnd('/')
        val region = env("PERMALAN_S3_REGION")
        val bucket = env("PERMALAN_S3_BUCKET")
        val accessKey = env("PERMALAN_S3_ACCESS_KEY")
        val secretKey = env("PERMALAN_S3_SECRET_KEY")
        assumeTrue(
            endpoint != null && region != null && bucket != null && accessKey != null && secretKey != null,
            "S3 live test skipped: set PERMALAN_S3_ENDPOINT, PERMALAN_S3_REGION, PERMALAN_S3_BUCKET, " +
                "PERMALAN_S3_ACCESS_KEY and PERMALAN_S3_SECRET_KEY",
        )

        val report = StringBuilder()
        fun log(s: String) {
            report.appendLine(s)
            println(s)
        }

        val prefix = "permalan-livetest/" + UUID.randomUUID().toString().take(8) + "/"
        val backend = S3Backend(S3Config(endpoint!!, region!!, bucket!!, prefix, accessKey!!, secretKey!!))
        try {
            val quota = backend.quota()
            log(
                "quota: used ${quota.usedBytes} B of ${quota.totalBytes shr 30} GiB; " +
                    "clock skew ${backend.serverTimeMillis() - System.currentTimeMillis()} ms",
            )

            // CAS on a small file
            assertNull(backend.readSmall("absent.json"))
            val first = assertIs<CasResult.Ok>(backend.writeIfMatch("cas.json", "v1".toByteArray(), null))
            assertIs<CasResult.Conflict>(backend.writeIfMatch("cas.json", "dup".toByteArray(), null))
            val second = assertIs<CasResult.Ok>(backend.writeIfMatch("cas.json", "v2".toByteArray(), first.etag))
            val stale = assertIs<CasResult.Conflict>(backend.writeIfMatch("cas.json", "v3".toByteArray(), first.etag))
            assertEquals(second.etag, stale.currentEtag)
            val read = assertNotNull(backend.readSmall("cas.json"))
            assertContentEquals("v2".toByteArray(), read.bytes)
            assertEquals(second.etag, read.etag)
            log("CAS: create-only, update, stale-update conflict -> OK")

            // Lease race between two managers
            val a = LeaseManager(backend, "lease.json", Holder("a", "Alex"))
            val b = LeaseManager(backend, "lease.json", Holder("b", "Bob"))
            assertIs<AcquireResult.Acquired>(a.tryAcquire(listOf(Transport("lan", "127.0.0.1:25565")), "mods", "1.21.1"))
            assertIs<AcquireResult.HeldBy>(b.tryAcquire(emptyList(), "mods", "1.21.1"))
            log("Lease: A acquired, B HeldBy -> OK")

            // Blob upload, ranged read, download, list, delete
            val data = Random(42).nextBytes(200_000 + 123)
            val file = tmp.resolve("upload.bin")
            Files.write(file, data)
            var lastProgress = -1L
            backend.upload("packs/upload.bin", file) { lastProgress = it }
            assertEquals(data.size.toLong(), lastProgress)
            assertContentEquals(data.copyOfRange(1000, 1000 + 4321), backend.readRange("packs/upload.bin", 1000, 4321))

            val downloaded = tmp.resolve("download/upload.bin")
            backend.download("packs/upload.bin", downloaded)
            assertContentEquals(data, Files.readAllBytes(downloaded))
            log("upload/range/download: ${data.size} B -> OK")

            val listed = backend.list("packs/")
            assertEquals(listOf("packs/upload.bin"), listed.map { it.path })
            assertEquals(data.size.toLong(), listed.single().size)

            backend.delete("packs/upload.bin")
            assertNull(backend.readSmall("packs/upload.bin"))
            backend.delete("packs/upload.bin") // deleting an absent object is not an error
            log("list/delete -> OK")
            assertTrue(backend.list("").none { it.path == "packs/upload.bin" })
        } finally {
            runCatching { backend.list("").forEach { backend.delete(it.path) } }
            log("cleanup done")
            Files.createDirectories(Paths.get("build"))
            Paths.get("build/s3-live-report.txt").writeText(report.toString())
        }
    }

    private fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }
}
