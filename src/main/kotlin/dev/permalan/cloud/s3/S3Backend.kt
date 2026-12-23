package dev.permalan.cloud.s3

import dev.permalan.cloud.HttpRetry
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import dev.permalan.cloud.copyReporting
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Flow
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * S3-compatible object storage backend (Cloudflare R2, Backblaze B2, AWS S3, MinIO) using path-style
 * URLs `<endpoint>/<bucket>/<prefix><path>` signed with AWS Signature Version 4.
 *
 * Logging never includes secrets, signatures or URLs with query strings: only the HTTP method,
 * the object key and the response status.
 */
class S3Backend(
    private val cfg: S3Config,
    // Several packs at once: with HTTP/2 they would share one connection, and one that stalls would stop them all.
    private val http: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(java.time.Duration.ofSeconds(20))
        .build(),
    private val sleeper: (Long) -> Unit = { millis -> Thread.sleep(millis) },
) : StorageBackend {

    override val id: String = "s3"

    override val uploadParallelism: Int get() = 4
    override val readsParts: Boolean get() = true

    // ---------------------------------------------------------------- StorageBackend

    override fun readSmall(path: String): Versioned? {
        val key = objectKey(path)
        val uri = objectUri(key)
        val response = execute("GET", key, HttpResponse.BodyHandlers.ofByteArray()) {
            signedBuilder("GET", uri, emptyMap(), EMPTY_SHA256).GET().build()
        }
        return when (response.statusCode()) {
            200 -> Versioned(response.body(), requiredEtag("readSmall", response))
            404 -> null
            else -> throw ioError("readSmall", "GET", key, response)
        }
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        val key = objectKey(path)
        val uri = objectUri(key)
        val headers = if (expectedEtag != null) {
            mapOf("If-Match" to quoted(expectedEtag))
        } else {
            mapOf("If-None-Match" to "*")
        }
        val payloadHash = SigV4.sha256Hex(bytes)
        val response = execute(
            method = "PUT",
            key = key,
            bodyHandler = HttpResponse.BodyHandlers.ofByteArray(),
            // Conditional update (If-Match) is not retried on server 5xx (the write may have been
            // committed); transport I/O errors and 429/503 are still retried. Create-only keeps 5xx retry.
            retryOnServerError = expectedEtag == null,
        ) {
            signedBuilder("PUT", uri, headers, payloadHash)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build()
        }
        return when (response.statusCode()) {
            in 200..299 -> CasResult.Ok(requiredEtag("writeIfMatch", response))
            412, 409 -> CasResult.Conflict(headEtag(key))
            else -> throw ioError("writeIfMatch", "PUT", key, response)
        }
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val key = objectKey(path)
        val uri = objectUri(key)
        val total = Files.size(file)
        val response = execute(
            method = "PUT",
            key = key,
            bodyHandler = HttpResponse.BodyHandlers.ofByteArray(),
        ) {
            val source = HttpRequest.BodyPublishers.ofInputStream {
                CountingInputStream(Files.newInputStream(file), progress)
            }
            val publisher = FixedLengthPublisher(source, total)
            signedBuilder("PUT", uri, emptyMap(), UNSIGNED_PAYLOAD)
                .PUT(publisher)
                .build()
        }
        if (response.statusCode() !in 200..299) throw ioError("upload", "PUT", key, response)
        progress(total)
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val key = objectKey(path)
        val uri = objectUri(key)
        val rangeEnd = offset + length.toLong() - 1
        val headers = mapOf("Range" to "bytes=$offset-$rangeEnd")
        val response = execute("GET", key, HttpResponse.BodyHandlers.ofByteArray()) {
            signedBuilder("GET", uri, headers, EMPTY_SHA256).GET().build()
        }
        return when (response.statusCode()) {
            206 -> {
                val body = response.body()
                if (body.size > length) body.copyOf(length) else body
            }
            200 -> {
                val all = response.body()
                if (offset >= all.size) {
                    ByteArray(0)
                } else {
                    val start = offset.toInt()
                    val end = minOf(all.size.toLong(), offset + length.toLong()).toInt()
                    all.copyOfRange(start, end)
                }
            }
            416 -> ByteArray(0)
            404 -> {
                PermaLan.LOG.warn("S3 {} {} -> HTTP {}", "GET", key, 404)
                throw IOException("S3 file not found: $path")
            }
            else -> throw ioError("readRange", "GET", key, response)
        }
    }

    override fun download(path: String, target: Path) {
        download(path, target, onBytes = {})
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        val key = objectKey(path)
        val uri = objectUri(key)
        val absoluteTarget = target.toAbsolutePath()
        val parent = absoluteTarget.parent ?: throw IOException("Target has no parent directory: $target")
        Files.createDirectories(parent)

        val response = execute(
            method = "GET",
            key = key,
            bodyHandler = HttpResponse.BodyHandlers.ofInputStream(),
            closeBody = { stream -> runCatching { stream.close() } },
        ) {
            signedBuilder("GET", uri, emptyMap(), EMPTY_SHA256).GET().build()
        }
        if (response.statusCode() != 200) {
            val status = response.statusCode()
            val body = response.body().use { stream -> stream.readNBytes(512) }
            PermaLan.LOG.warn("S3 {} {} -> HTTP {}", "GET", key, status)
            if (status == 404) throw IOException("S3 file not found: $path")
            throw IOException(errorMessage("download", "GET", key, status, body))
        }

        val name = absoluteTarget.fileName.toString()
        val tempPrefix = if (name.length < 2) ".$name." else "$name."
        val temp = Files.createTempFile(parent, tempPrefix, ".tmp")
        try {
            response.body().use { stream ->
                copyReporting(stream, temp, onBytes)
            }
            try {
                Files.move(
                    temp,
                    absoluteTarget,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, absoluteTarget, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(temp) }
            throw e
        }
    }

    override fun list(prefix: String): List<RemoteFile> {
        val result = mutableListOf<RemoteFile>()
        val remotePrefix = cfg.prefix + prefix.trimStart('/')
        val base = cfg.endpoint + "/" + SigV4.encodePath(cfg.bucket)
        var token: String? = null
        while (true) {
            val currentToken = token
            val query = buildString {
                append("list-type=2&prefix=").append(SigV4.encodeComponent(remotePrefix))
                if (currentToken != null) {
                    append("&continuation-token=").append(SigV4.encodeComponent(currentToken))
                }
            }
            val uri = URI.create("$base?$query")
            val response = execute("GET", remotePrefix, HttpResponse.BodyHandlers.ofByteArray()) {
                signedBuilder("GET", uri, emptyMap(), EMPTY_SHA256).GET().build()
            }
            if (response.statusCode() != 200) throw ioError("list", "GET", remotePrefix, response)

            val page = parseListPage(response.body())
            for (entry in page.entries) {
                val relative = if (entry.key.startsWith(cfg.prefix)) {
                    entry.key.substring(cfg.prefix.length)
                } else {
                    entry.key
                }
                result.add(RemoteFile(relative, entry.size, entry.etag))
            }
            if (!page.isTruncated) break
            val next = page.nextContinuationToken
            if (next.isNullOrEmpty()) break
            token = next
        }
        return result
    }

    override fun delete(path: String) {
        val key = objectKey(path)
        val uri = objectUri(key)
        val response = execute("DELETE", key, HttpResponse.BodyHandlers.ofByteArray()) {
            signedBuilder("DELETE", uri, emptyMap(), EMPTY_SHA256).DELETE().build()
        }
        when (response.statusCode()) {
            in 200..299, 404 -> Unit
            else -> throw ioError("delete", "DELETE", key, response)
        }
    }

    override fun quota(): Quota {
        // S3 has no quota API: report the files under our prefix against a synthetic 10 GiB allowance.
        val used = list("").sumOf { it.size }
        return Quota(totalBytes = 10L shl 30, usedBytes = used)
    }

    override fun serverTimeMillis(): Long {
        return try {
            val request = signedBuilder("HEAD", bucketUri(), emptyMap(), EMPTY_SHA256).method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody()).build()
            val response = http.send(request, HttpResponse.BodyHandlers.discarding())
            val date = response.headers().firstValue("Date").orElse(null)
            parseRfc1123(date) ?: System.currentTimeMillis()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            System.currentTimeMillis()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
    }

    // ---------------------------------------------------------------- request plumbing

    private fun objectKey(path: String): String = cfg.prefix + path.trimStart('/')

    private fun objectUri(key: String): URI =
        URI.create(cfg.endpoint + "/" + SigV4.encodePath(cfg.bucket + "/" + key))

    private fun bucketUri(): URI =
        URI.create(cfg.endpoint + "/" + SigV4.encodePath(cfg.bucket))

    private fun signedBuilder(
        method: String,
        uri: URI,
        headers: Map<String, String>,
        payloadHash: String,
    ): HttpRequest.Builder {
        val signed = SigV4.sign(
            method = method,
            url = uri,
            headers = headers,
            payloadHash = payloadHash,
            accessKeyId = cfg.accessKeyId,
            secretAccessKey = cfg.secretAccessKey,
            region = cfg.region,
        )
        val builder = HttpRequest.newBuilder(uri)
        for ((name, value) in headers) builder.header(name, value)
        for ((name, value) in signed) builder.header(name, value)
        return builder
    }

    private fun <T> execute(
        method: String,
        key: String,
        bodyHandler: HttpResponse.BodyHandler<T>,
        closeBody: (T) -> Unit = {},
        retryOnServerError: Boolean = true,
        makeRequest: () -> HttpRequest,
    ): HttpResponse<T> = HttpRetry.send(
        what = "S3 $method $key",
        sleeper = sleeper,
        retryOnServerError = retryOnServerError,
        closeBody = closeBody,
    ) { http.send(makeRequest(), bodyHandler) }

    // ---------------------------------------------------------------- ETag / HEAD helpers

    private fun stripEtag(raw: String): String {
        var value = raw.trim()
        if (value.startsWith("W/")) value = value.substring(2)
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length - 1)
        }
        return value
    }

    private fun requiredEtag(op: String, response: HttpResponse<*>): String =
        response.headers().firstValue("ETag").orElse(null)?.let(::stripEtag)
            ?: throw IOException("S3 $op: response missing ETag header")

    private fun quoted(etag: String): String = "\"" + etag.trim().trim('"') + "\""

    private fun headEtag(key: String): String? {
        val response = execute(
            method = "HEAD",
            key = key,
            bodyHandler = HttpResponse.BodyHandlers.discarding(),
        ) {
            signedBuilder("HEAD", objectUri(key), emptyMap(), EMPTY_SHA256).method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody()).build()
        }
        return when (response.statusCode()) {
            200 -> requiredEtag("headEtag", response)
            404 -> null
            else -> throw statusError("headEtag", "HEAD", key, response.statusCode())
        }
    }

    // ---------------------------------------------------------------- errors

    private fun ioError(op: String, method: String, key: String, response: HttpResponse<ByteArray>): IOException {
        val status = response.statusCode()
        PermaLan.LOG.warn("S3 {} {} -> HTTP {}", method, key, status)
        return IOException(errorMessage(op, method, key, status, response.body()))
    }

    private fun statusError(op: String, method: String, key: String, status: Int): IOException {
        PermaLan.LOG.warn("S3 {} {} -> HTTP {}", method, key, status)
        return IOException("S3 $op failed ($method $key): HTTP $status")
    }

    private fun errorMessage(op: String, method: String, key: String, status: Int, body: ByteArray): String {
        val snippet = String(body, StandardCharsets.UTF_8).trim().replace(WHITESPACE, " ").take(200)
        return "S3 $op failed ($method $key): HTTP $status${if (snippet.isNotEmpty()) " $snippet" else ""}"
    }

    private fun parseRfc1123(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
    }

    // ---------------------------------------------------------------- ListObjectsV2 XML

    private data class ListEntry(val key: String, val size: Long, val etag: String)
    private data class ListPage(val entries: List<ListEntry>, val isTruncated: Boolean, val nextContinuationToken: String?)

    private fun parseListPage(xml: ByteArray): ListPage {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        // Disable DOCTYPE declarations and external entities (XXE).
        runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
        runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
        val document = try {
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(object : ErrorHandler {
                override fun warning(e: SAXParseException) = Unit
                override fun error(e: SAXParseException) = throw e
                override fun fatalError(e: SAXParseException) = throw e
            })
            builder.parse(ByteArrayInputStream(xml))
        } catch (e: Exception) {
            throw IOException("S3 list: invalid XML response", e)
        }
        val root = document.documentElement ?: throw IOException("S3 list: empty XML response")
        val isTruncated = childText(root, "IsTruncated")?.trim().equals("true", ignoreCase = true)
        val nextToken = childText(root, "NextContinuationToken")?.trim()?.takeIf { it.isNotEmpty() }
        val entries = childrenNamed(root, "Contents").map { contents ->
            val key = childText(contents, "Key") ?: throw IOException("S3 list: Contents entry missing Key")
            val size = childText(contents, "Size")?.trim()?.toLongOrNull() ?: 0L
            val etag = stripEtag(childText(contents, "ETag") ?: "")
            ListEntry(key, size, etag)
        }
        return ListPage(entries, isTruncated, nextToken)
    }

    private fun childElements(element: Element): List<Element> {
        val nodes = element.childNodes
        val out = ArrayList<Element>(nodes.length)
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) out.add(node as Element)
        }
        return out
    }

    private fun localName(element: Element): String = (element.nodeName ?: "").substringAfter(':')

    private fun childrenNamed(parent: Element, name: String): List<Element> =
        childElements(parent).filter { localName(it) == name }

    private fun childText(parent: Element, name: String): String? =
        childElements(parent).firstOrNull { localName(it) == name }?.textContent

    private companion object {
        const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
        const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val WHITESPACE = Regex("\\s+")
    }
}

/** Body publisher that reports a known content length so HttpClient sends Content-Length instead of chunked. */
private class FixedLengthPublisher(
    private val delegate: HttpRequest.BodyPublisher,
    private val length: Long,
) : HttpRequest.BodyPublisher {
    override fun contentLength(): Long = length

    override fun subscribe(subscriber: Flow.Subscriber<in ByteBuffer>) {
        delegate.subscribe(subscriber)
    }
}

/** Input stream that reports the number of bytes read so far after every read. */
private class CountingInputStream(
    input: InputStream,
    private val onProgress: (Long) -> Unit,
) : FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) {
            count++
            onProgress(count)
        }
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val read = super.read(b, off, len)
        if (read > 0) {
            count += read
            onProgress(count)
        }
        return read
    }
}
