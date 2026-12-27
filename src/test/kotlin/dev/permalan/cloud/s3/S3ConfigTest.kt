// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class S3ConfigTest {

    private val base = S3Config(
        endpoint = "https://acc123.r2.cloudflarestorage.com",
        region = "auto",
        bucket = "my-bucket.1",
        prefix = "permalan/w1/",
        accessKeyId = "AKIA123",
        secretAccessKey = "sec/+=key",
    )

    @Test
    fun appKeyAndCredentialFormatAndRoundTrip() {
        assertEquals("s3v1|https://acc123.r2.cloudflarestorage.com|auto|my-bucket.1|permalan/w1/", base.appKey())
        assertEquals("AKIA123:sec/+=key", base.credential())
        assertFalse(base.appKey().contains("AKIA123"))
        assertFalse(base.appKey().contains("sec/+=key"))
        assertEquals(base, S3Config.parse(base.appKey(), base.credential()))
        assertFalse(base.toString().contains("sec/+=key"))
        assertFalse(base.toString().contains("AKIA123"))
        assertNotEquals(base, base.copy(bucket = "other-bucket"))
    }

    @Test
    fun parseNormalizesTrailingSlashAndPrefix() {
        val cfg = S3Config.parse(
            "s3v1|https://minio.example.com:9000/|us-east-1|bucket1|/worlds/sub",
            "id123:secret:with:colons",
        )
        assertEquals("https://minio.example.com:9000", cfg.endpoint)
        assertEquals("us-east-1", cfg.region)
        assertEquals("bucket1", cfg.bucket)
        assertEquals("worlds/sub/", cfg.prefix)
        assertEquals("id123", cfg.accessKeyId)
        assertEquals("secret:with:colons", cfg.secretAccessKey)
        // Normalized values round-trip unchanged.
        assertEquals(cfg, S3Config.parse(cfg.appKey(), cfg.credential()))
    }

    @Test
    fun parseKeepsEmptyAndCompletePrefixes() {
        val empty = S3Config.parse("s3v1|https://localhost:9000|us-east-1|bucket1|", "id:sec")
        assertEquals("", empty.prefix)
        val normalized = S3Config.parse("s3v1|https://localhost:9000|us-east-1|bucket1|/abc/", "id:sec")
        assertEquals("abc/", normalized.prefix)
        val plain = S3Config.parse("s3v1|https://localhost:9000|us-east-1|bucket1|abc", "id:sec")
        assertEquals("abc/", plain.prefix)
        val pipe = S3Config.parse("s3v1|https://localhost:9000|us-east-1|bucket1|a|b/", "id:sec")
        assertEquals("a|b/", pipe.prefix)
    }

    @Test
    fun parseRejectsBadInput() {
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v2|https://h.example|r|bkt|", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v1|https://h.example|r|bkt", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("garbage", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse(base.appKey(), "no-colon") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse(base.appKey(), ":secret") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse(base.appKey(), "id:") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse(base.appKey(), "") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v1|ftp://h.example|r|bkt|", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v1|https://h.example/path|r|bkt|", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v1|https://h.example||bkt|", "id:sec") }
        assertFailsWith<IllegalArgumentException> { S3Config.parse("s3v1|https://h.example|r|AB|", "id:sec") }
    }

    @Test
    fun endpointValidation() {
        // Valid endpoints.
        S3Config("https://s3.amazonaws.com", "us-east-1", "bucket1", "", "id", "sec")
        S3Config("https://s3.eu-central-1.amazonaws.com:443", "us-east-1", "bucket1", "", "id", "sec")
        S3Config("http://localhost:9000", "us-east-1", "bucket1", "", "id", "sec")
        S3Config("http://127.0.0.1:9000", "us-east-1", "bucket1", "", "id", "sec")
        S3Config("https://localhost", "us-east-1", "bucket1", "", "id", "sec")

        // Invalid endpoints.
        for (bad in listOf(
            "",
            "not a url",
            "http://example.com",
            "http://localhost.evil.com",
            "ftp://example.com",
            "s3://bucket",
            "https://example.com/",
            "https://example.com/path",
            "https://example.com?x=1",
            "https://example.com#frag",
            "https://user:pass@example.com",
            "https://example.com:0",
            "https://example.com:70000",
            "https://example.com:abc",
            "https://exa mple.com",
        )) {
            assertFailsWith<IllegalArgumentException>("expected rejection of endpoint '$bad'") {
                S3Config(bad, "us-east-1", "bucket1", "", "id", "sec")
            }
        }
    }

    @Test
    fun bucketRegionPrefixAndCredentialValidation() {
        fun cfg(
            bucket: String = "bucket1",
            region: String = "us-east-1",
            prefix: String = "",
            accessKeyId: String = "id",
            secretAccessKey: String = "sec",
        ) = S3Config("https://example.com", region, bucket, prefix, accessKeyId, secretAccessKey)

        assertEquals("a.b-c", cfg(bucket = "a.b-c").bucket)
        assertEquals("a".repeat(63), cfg(bucket = "a".repeat(63)).bucket)
        assertEquals("a".repeat(3), cfg(bucket = "a".repeat(3)).bucket)

        for (bad in listOf("ab", "a".repeat(64), "Upper", "bad_bucket", "bad bucket", "bad/bucket")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of bucket '$bad'") { cfg(bucket = bad) }
        }
        for (bad in listOf("", "   ", "us east", "us|east", "us\neast")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of region '$bad'") { cfg(region = bad) }
        }
        for (bad in listOf("foo", "/foo/", "/")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of prefix '$bad'") { cfg(prefix = bad) }
        }
        assertEquals("foo/", cfg(prefix = "foo/").prefix)

        for (bad in listOf("", "a:b", "a b", "a\tb")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of accessKeyId '$bad'") { cfg(accessKeyId = bad) }
        }
        for (bad in listOf("", "a b", "a\nb", "a\tb")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of secret '$bad'") { cfg(secretAccessKey = bad) }
        }
    }

    @Test
    fun r2EndpointHelper() {
        assertEquals("https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com", S3Config.r2Endpoint("0123456789abcdef0123456789abcdef"))
        val r2 = S3Config(S3Config.r2Endpoint("abc123"), "auto", "my-r2-bucket", "", "id", "sec")
        assertEquals("https://abc123.r2.cloudflarestorage.com", r2.endpoint)
        assertEquals("auto", r2.region)
        for (bad in listOf("", "a b", "a.b", "a/b", "a|b")) {
            assertFailsWith<IllegalArgumentException>("expected rejection of account id '$bad'") { S3Config.r2Endpoint(bad) }
        }
    }
}
