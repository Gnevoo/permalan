// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import java.net.URI
import java.net.URISyntaxException

/**
 * Connection settings for an S3-compatible object store (Cloudflare R2, Backblaze B2, AWS S3, MinIO...).
 *
 * Secrets live only in [accessKeyId] / [secretAccessKey]. The non-secret part is persisted as [appKey]
 * (`s3v1|<endpoint>|<region>|<bucket>|<prefix>`) and the credentials as [credential] (`<accessKeyId>:<secretAccessKey>`).
 */
data class S3Config(
    val endpoint: String,
    val region: String,
    val bucket: String,
    val prefix: String,
    val accessKeyId: String,
    val secretAccessKey: String,
) {
    init {
        validateEndpoint(endpoint)
        require(region.isNotEmpty() && region.isNotBlank()) { "S3 region must not be empty" }
        require(region.none { it == '|' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
            "S3 region is invalid"
        }
        require(bucket.length in 3..63 && bucket.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) {
            "S3 bucket must be 3-63 characters of [a-z0-9.-]"
        }
        require(prefix.isEmpty() || (prefix.endsWith("/") && !prefix.startsWith("/"))) {
            "S3 prefix must be empty or end with '/'"
        }
        require(accessKeyId.isNotEmpty() && accessKeyId.none { it == ':' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
            "S3 access key id is invalid"
        }
        require(secretAccessKey.isNotEmpty() && secretAccessKey.none { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
            "S3 secret access key is invalid"
        }
    }

    /** Stored in CloudAccount.appKey / Invite.appKey: "s3v1|<endpoint>|<region>|<bucket>|<prefix>" (no secrets). */
    fun appKey(): String = "s3v1|$endpoint|$region|$bucket|$prefix"

    /** Stored in CloudAccount.refreshToken / Invite.refreshToken: "<accessKeyId>:<secretAccessKey>". */
    fun credential(): String = "$accessKeyId:$secretAccessKey"

    /** Never expose the credentials through toString(). */
    override fun toString(): String =
        "S3Config(endpoint=$endpoint, region=$region, bucket=$bucket, prefix=$prefix, accessKeyId=<redacted>, secretAccessKey=<redacted>)"

    companion object {
        private const val VERSION = "s3v1"
        private val HOST_RE = Regex("[A-Za-z0-9.-]+")
        private val ACCOUNT_ID_RE = Regex("[A-Za-z0-9-]+")

        /** Parses [appKey] and [credential]; throws IllegalArgumentException on bad input. */
        fun parse(appKey: String, credential: String): S3Config {
            val parts = appKey.split('|', limit = 5)
            require(parts.size == 5 && parts[0] == VERSION) { "Invalid S3 app key format" }
            val endpoint = parts[1].trimEnd('/')
            val region = parts[2]
            val bucket = parts[3]
            val prefix = normalizePrefix(parts[4])

            val sep = credential.indexOf(':')
            require(sep > 0 && sep < credential.length - 1) { "Invalid S3 credential format" }
            val accessKeyId = credential.substring(0, sep)
            val secretAccessKey = credential.substring(sep + 1)
            return S3Config(endpoint, region, bucket, prefix, accessKeyId, secretAccessKey)
        }

        /** Cloudflare R2 helper: endpoint for an account id = "https://<accountId>.r2.cloudflarestorage.com", region "auto". */
        fun r2Endpoint(accountId: String): String {
            require(accountId.isNotEmpty() && ACCOUNT_ID_RE.matches(accountId)) { "Invalid Cloudflare R2 account id" }
            return "https://$accountId.r2.cloudflarestorage.com"
        }

        private fun normalizePrefix(raw: String): String {
            var prefix = raw.trimStart('/')
            if (prefix.isNotEmpty() && !prefix.endsWith("/")) prefix += "/"
            return prefix
        }

        private fun validateEndpoint(endpoint: String) {
            require(endpoint.isNotEmpty() && endpoint.none { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
                "S3 endpoint is invalid"
            }
            val uri = try {
                URI(endpoint)
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("S3 endpoint is not a valid URL")
            }
            val scheme = uri.scheme
            require(scheme == "https" || scheme == "http") { "S3 endpoint must start with https://" }
            require(uri.rawUserInfo == null) { "S3 endpoint must not include user info" }
            val host = uri.host
            require(!host.isNullOrEmpty() && HOST_RE.matches(host)) { "S3 endpoint must include a valid host" }
            require(uri.rawPath.isNullOrEmpty()) { "S3 endpoint must not include a path" }
            require(uri.rawQuery == null && uri.rawFragment == null) { "S3 endpoint must not include a query or fragment" }
            val authority = uri.rawAuthority ?: ""
            if (authority.contains(':')) {
                val port = uri.port
                require(port in 1..65535 && authority.endsWith(":$port")) { "S3 endpoint port is invalid" }
            }
            if (scheme == "http") {
                require(host.equals("localhost", ignoreCase = true) || host == "127.0.0.1") {
                    "S3 endpoint must use https (http is allowed only for localhost/127.0.0.1)"
                }
            }
        }
    }
}
