// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import dev.hopline.util.Hashing
import dev.hopline.util.toHex
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure AWS Signature Version 4 signer (S3 flavour). No network access and no logging.
 *
 * Canonical URI is the raw (already percent-encoded) path of the URL; callers build the URL with
 * [encodePath] so that every path segment is encoded exactly once with uppercase %XX escapes.
 */
object SigV4 {
    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private const val TERMINATOR = "aws4_request"
    private val AMZ_DATE: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DATE_STAMP: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
    private const val HEX_UPPER = "0123456789ABCDEF"

    private val UNRESERVED = BooleanArray(128).apply {
        for (c in 'A'..'Z') this[c.code] = true
        for (c in 'a'..'z') this[c.code] = true
        for (c in '0'..'9') this[c.code] = true
        this['-'.code] = true
        this['_'.code] = true
        this['.'.code] = true
        this['~'.code] = true
    }

    /** RFC 3986 unreserved characters stay; everything else becomes %XX (uppercase) from UTF-8 bytes. */
    fun encodeComponent(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 3)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 128 && UNRESERVED[v]) {
                sb.append(v.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_UPPER[v ushr 4])
                sb.append(HEX_UPPER[v and 0x0F])
            }
        }
        return sb.toString()
    }

    /** Encodes a path segment by segment, keeping "/" as separator. A leading "/" is preserved. */
    fun encodePath(path: String): String =
        path.split('/').joinToString("/") { encodeComponent(it) }

    fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    /**
     * Returns the headers to add: Authorization, x-amz-date and x-amz-content-sha256.
     * The host header is signed (from the URL authority unless explicitly passed) but not returned.
     */
    fun sign(
        method: String,
        url: URI,
        headers: Map<String, String>,
        payloadHash: String,
        accessKeyId: String,
        secretAccessKey: String,
        region: String,
        service: String = "s3",
        now: Instant = Instant.now(),
    ): Map<String, String> {
        val amzDate = AMZ_DATE.format(now)
        val dateStamp = DATE_STAMP.format(now)
        val scope = "$dateStamp/$region/$service/$TERMINATOR"

        val (canonicalRequest, signedHeaders) = canonicalRequest(method, url, headers, payloadHash, amzDate)
        val stringToSign = buildString {
            append(ALGORITHM).append('\n')
            append(amzDate).append('\n')
            append(scope).append('\n')
            append(sha256Hex(canonicalRequest))
        }
        val key = signingKey(secretAccessKey, dateStamp, region, service)
        val signature = hexLower(hmacSha256(key, stringToSign.toByteArray(StandardCharsets.UTF_8)))
        val authorization = "$ALGORITHM Credential=$accessKeyId/$scope, SignedHeaders=$signedHeaders, Signature=$signature"

        return linkedMapOf(
            "Authorization" to authorization,
            "x-amz-date" to amzDate,
            "x-amz-content-sha256" to payloadHash,
        )
    }

    internal fun canonicalRequest(
        method: String,
        url: URI,
        headers: Map<String, String>,
        payloadHash: String,
        amzDate: String,
    ): Pair<String, String> {
        val signed = signingHeaders(url, headers, payloadHash, amzDate)
        val signedHeaders = signed.keys.joinToString(";")
        val canonicalHeaders = buildString {
            for ((name, value) in signed) {
                append(name).append(':').append(value).append('\n')
            }
        }
        val text = buildString {
            append(method.uppercase(Locale.ROOT)).append('\n')
            append(canonicalUri(url)).append('\n')
            append(canonicalQuery(url.rawQuery)).append('\n')
            append(canonicalHeaders).append('\n')
            append(signedHeaders).append('\n')
            append(payloadHash)
        }
        return text to signedHeaders
    }

    /**
     * Parses a raw query string, percent-decodes each name/value, re-encodes them per SigV4 and sorts
     * by encoded name (then encoded value). "+" is a literal plus, as in RFC 3986 queries.
     */
    internal fun canonicalQuery(rawQuery: String?): String {
        if (rawQuery.isNullOrEmpty()) return ""
        val encoded = rawQuery.split('&')
            .filter { it.isNotEmpty() }
            .map { part ->
                val eq = part.indexOf('=')
                val rawName = if (eq >= 0) part.substring(0, eq) else part
                val rawValue = if (eq >= 0) part.substring(eq + 1) else ""
                encodeComponent(percentDecode(rawName)) to encodeComponent(percentDecode(rawValue))
            }
        encoded.sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
            .let { sorted ->
                return sorted.joinToString("&") { (name, value) -> "$name=$value" }
            }
    }

    private fun canonicalUri(url: URI): String {
        val raw = url.rawPath
        return when {
            raw.isNullOrEmpty() -> "/"
            raw.startsWith("/") -> raw
            else -> "/$raw"
        }
    }

    private fun signingHeaders(
        url: URI,
        headers: Map<String, String>,
        payloadHash: String,
        amzDate: String,
    ): TreeMap<String, String> {
        val result = TreeMap<String, String>()
        var explicitHost: String? = null
        for ((rawName, rawValue) in headers) {
            val name = rawName.trim().lowercase(Locale.ROOT)
            if (name.isEmpty()) continue
            when (name) {
                "authorization", "x-amz-date", "x-amz-content-sha256" -> Unit // supplied by the signer
                "host" -> explicitHost = rawValue.trim()
                else -> result[name] = rawValue.trim()
            }
        }
        result["host"] = explicitHost ?: hostFromUri(url)
        result["x-amz-date"] = amzDate
        result["x-amz-content-sha256"] = payloadHash
        return result
    }

    private fun hostFromUri(url: URI): String {
        val host = url.host ?: throw IllegalArgumentException("URL has no host: $url")
        val port = url.port
        val defaultPort = if (url.scheme.equals("https", ignoreCase = true)) 443 else 80
        return if (port == -1 || port == defaultPort) host else "$host:$port"
    }

    private fun signingKey(secretAccessKey: String, dateStamp: String, region: String, service: String): ByteArray {
        val kDate = hmacSha256(("AWS4$secretAccessKey").toByteArray(StandardCharsets.UTF_8), dateStamp.toByteArray(StandardCharsets.UTF_8))
        val kRegion = hmacSha256(kDate, region.toByteArray(StandardCharsets.UTF_8))
        val kService = hmacSha256(kRegion, service.toByteArray(StandardCharsets.UTF_8))
        return hmacSha256(kService, TERMINATOR.toByteArray(StandardCharsets.UTF_8))
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hexLower(bytes: ByteArray): String = bytes.toHex()

    private fun percentDecode(value: String): String {
        if (value.indexOf('%') < 0) return value
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == '%'.code && i + 2 < bytes.size) {
                val hi = hexDigit(bytes[i + 1])
                val lo = hexDigit(bytes[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            out.write(b)
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun hexDigit(b: Byte): Int = when (val c = b.toInt().toChar()) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
