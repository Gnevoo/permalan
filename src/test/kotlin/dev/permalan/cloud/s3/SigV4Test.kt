// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SigV4Test {

    private val emptyPayloadHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    @Test
    fun awsS3GetObjectWithRangeExample() {
        // Published AWS SigV4 example: S3 GET Object with a Range header (example credentials, not real).
        val now = Instant.parse("2013-05-24T00:00:00Z")
        val result = SigV4.sign(
            method = "GET",
            url = URI("https://examplebucket.s3.amazonaws.com/test.txt"),
            headers = mapOf("Range" to "bytes=0-9"),
            payloadHash = emptyPayloadHash,
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1",
            now = now,
        )

        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
                "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            result["Authorization"],
        )
        assertEquals("20130524T000000Z", result["x-amz-date"])
        assertEquals(emptyPayloadHash, result["x-amz-content-sha256"])
        assertEquals(setOf("Authorization", "x-amz-date", "x-amz-content-sha256"), result.keys)
    }

    @Test
    fun canonicalQueryEncodesAndSortsParams() {
        assertEquals(
            "X-Amz-Date=20130524T000000Z&list-type=2&prefix=permalan%2Fw1%20x",
            SigV4.canonicalQuery("list-type=2&prefix=permalan%2Fw1%20x&X-Amz-Date=20130524T000000Z"),
        )
        assertEquals(
            "a=1&a=hello%20world&b=2&c=%C3%BC",
            SigV4.canonicalQuery("b=2&a=hello%20world&a=1&c=%C3%BC"),
        )
        // "+" is a literal plus in a query, so it must be encoded as %2B (space is %20).
        assertEquals("q=a%2Bb", SigV4.canonicalQuery("q=a+b"))
        assertEquals("", SigV4.canonicalQuery(null))
        assertEquals("", SigV4.canonicalQuery(""))
    }

    @Test
    fun canonicalRequestUsesRawPathSortedHeadersAndCanonicalQuery() {
        val (canonical, signedHeaders) = SigV4.canonicalRequest(
            method = "get",
            url = URI("https://example.com/a%20b?prefix=z%2F&list-type=2"),
            headers = mapOf("Range" to " bytes=0-9 ", "X-Custom" to "V"),
            payloadHash = emptyPayloadHash,
            amzDate = "20130524T000000Z",
        )
        val expected = buildString {
            append("GET\n")
            append("/a%20b\n")
            append("list-type=2&prefix=z%2F\n")
            append("host:example.com\n")
            append("range:bytes=0-9\n")
            append("x-amz-content-sha256:$emptyPayloadHash\n")
            append("x-amz-date:20130524T000000Z\n")
            append("x-custom:V\n")
            append("\n")
            append("host;range;x-amz-content-sha256;x-amz-date;x-custom\n")
            append(emptyPayloadHash)
        }
        assertEquals(expected, canonical)
        assertEquals("host;range;x-amz-content-sha256;x-amz-date;x-custom", signedHeaders)
    }

    @Test
    fun hostIncludesNonDefaultPort() {
        val (canonical, signedHeaders) = SigV4.canonicalRequest(
            method = "GET",
            url = URI("http://127.0.0.1:9000/bucket/key"),
            headers = emptyMap(),
            payloadHash = emptyPayloadHash,
            amzDate = "20130524T000000Z",
        )
        assertTrue(canonical.contains("host:127.0.0.1:9000\n"), "canonical request: $canonical")
        assertEquals("host;x-amz-content-sha256;x-amz-date", signedHeaders)
    }

    @Test
    fun encodingHelpersFollowRfc3986() {
        assertEquals("a%20b%2Fc~-._", SigV4.encodeComponent("a b/c~-._"))
        assertEquals("%C3%BC", SigV4.encodeComponent("ü"))
        assertEquals("%25%2B", SigV4.encodeComponent("%+"))
        assertEquals("/dir/a%20b/c%2Bd/%C3%BC.txt", SigV4.encodePath("/dir/a b/c+d/ü.txt"))
        assertEquals("", SigV4.encodePath(""))
        assertEquals(emptyPayloadHash, SigV4.sha256Hex(""))
        assertTrue(SigV4.sha256Hex("abc").matches(Regex("[0-9a-f]{64}")))
    }
}
