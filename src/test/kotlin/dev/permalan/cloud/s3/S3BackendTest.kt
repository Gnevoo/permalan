// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.s3

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.permalan.cloud.CasResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.stream.Collectors
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class S3BackendTest {

    private lateinit var fake: FakeS3
    private lateinit var http: HttpClient
    private lateinit var backend: S3Backend

    @BeforeEach
    fun setUp() {
        fake = FakeS3(bucket = "test-bucket", accessKeyId = "testkey", secretAccessKey = "testsecret")
        http = HttpClient.newHttpClient()
        backend = backendFor("")
    }

    @AfterEach
    fun tearDown() {
        fake.close()
    }

    private fun backendFor(prefix: String, sleeper: (Long) -> Unit = {}): S3Backend {
        val cfg = S3Config(
            endpoint = fake.endpoint,
            region = "us-east-1",
            bucket = "test-bucket",
            prefix = prefix,
            accessKeyId = "testkey",
            secretAccessKey = "testsecret",
        )
        return S3Backend(cfg, http, sleeper)
    }

    // ---------------------------------------------------------------- readSmall / writeIfMatch

    @Test
    fun readSmallReturnsNullWhenAbsentAndVersionedWhenPresent() {
        assertNull(backend.readSmall("w1/state.json"))

        val bytes = "hello world".toByteArray()
        val result = assertIs<CasResult.Ok>(backend.writeIfMatch("w1/state.json", bytes, null))
        assertEquals(md5Hex(bytes), result.etag)
        assertContentEquals(bytes, fake.stored("w1/state.json"))

        val versioned = assertNotNull(backend.readSmall("w1/state.json"))
        assertEquals(result.etag, versioned.etag)
        assertContentEquals(bytes, versioned.bytes)
        assertEquals("s3", backend.id)
    }

    @Test
    fun writeIfMatchEnforcesCreateOnlyAndCompareAndSwap() {
        val first = assertIs<CasResult.Ok>(backend.writeIfMatch("cas.json", "v1".toByteArray(), null))

        // create-only against an existing file -> Conflict with the current etag
        val duplicate = assertIs<CasResult.Conflict>(backend.writeIfMatch("cas.json", "dup".toByteArray(), null))
        assertEquals(first.etag, duplicate.currentEtag)
        assertContentEquals("v1".toByteArray(), fake.stored("cas.json"))

        // update with the matching etag succeeds and changes the etag
        val second = assertIs<CasResult.Ok>(backend.writeIfMatch("cas.json", "v2".toByteArray(), first.etag))
        assertEquals(md5Hex("v2".toByteArray()), second.etag)
        assertNotEquals(first.etag, second.etag)

        // update with a stale etag -> Conflict carrying the current etag
        val stale = assertIs<CasResult.Conflict>(backend.writeIfMatch("cas.json", "v3".toByteArray(), first.etag))
        assertEquals(second.etag, stale.currentEtag)
        assertContentEquals("v2".toByteArray(), fake.stored("cas.json"))

        // update with an expected etag on a missing file -> Conflict(currentEtag = null)
        val missing = assertIs<CasResult.Conflict>(
            backend.writeIfMatch("absent.json", "v1".toByteArray(), md5Hex("other".toByteArray())),
        )
        assertNull(missing.currentEtag)
        assertNull(backend.readSmall("absent.json"))

        // the conditional headers reached the server (signed)
        val puts = fake.requestLog().filter { it.method == "PUT" }
        assertTrue(puts.any { it.header("If-None-Match") == "*" })
        assertTrue(puts.any { it.header("If-Match") == "\"${first.etag}\"" })
    }

    @Test
    fun writeIfMatchTreats409AsConflict() {
        fake.conflictStatus = 409
        val first = assertIs<CasResult.Ok>(backend.writeIfMatch("c.json", "a".toByteArray(), null))
        val duplicate = assertIs<CasResult.Conflict>(backend.writeIfMatch("c.json", "b".toByteArray(), null))
        assertEquals(first.etag, duplicate.currentEtag)
        val stale = assertIs<CasResult.Conflict>(backend.writeIfMatch("c.json", "c".toByteArray(), md5Hex("x".toByteArray())))
        assertEquals(first.etag, stale.currentEtag)
    }

    @Test
    fun non2xxUnexpectedStatusThrowsIOException() {
        fake.failNextRequests = 1
        fake.failStatus = 400
        assertFailsWith<IOException> { backend.readSmall("bad.json") }
    }

    // ---------------------------------------------------------------- upload / readRange / download

    @Test
    fun uploadStreamsFileWithContentLengthAndReportsProgress(@TempDir tmp: Path) {
        val data = ByteArray(64 * 1024 + 17) { (it % 251).toByte() }
        val file = tmp.resolve("blob.bin")
        Files.write(file, data)

        val progressValues = Collections.synchronizedList(mutableListOf<Long>())
        backend.upload("packs/blob.bin", file) { progressValues.add(it) }

        assertContentEquals(data, fake.stored("packs/blob.bin"))
        assertTrue(progressValues.isNotEmpty())
        assertEquals(data.size.toLong(), progressValues.last())
        assertTrue(progressValues.zipWithNext().all { (a, b) -> b >= a }, "progress must be monotonic")

        val put = fake.requestLog().last { it.method == "PUT" && it.rawPath == "/test-bucket/packs/blob.bin" }
        assertEquals("UNSIGNED-PAYLOAD", put.header("x-amz-content-sha256"))
        assertTrue(put.header("Authorization")!!.startsWith("AWS4-HMAC-SHA256 Credential=testkey/"))
        assertEquals(data.size.toString(), fake.lastUploadContentLength)
        assertNull(fake.lastUploadTransferEncoding, "upload must not be chunked")

        val versioned = assertNotNull(backend.readSmall("packs/blob.bin"))
        assertContentEquals(data, versioned.bytes)
        assertEquals(md5Hex(data), versioned.etag)
    }

    @Test
    fun uploadOfEmptyFileWorks(@TempDir tmp: Path) {
        val file = tmp.resolve("empty.bin")
        Files.write(file, ByteArray(0))
        val progressValues = mutableListOf<Long>()
        backend.upload("empty.bin", file) { progressValues.add(it) }
        assertContentEquals(ByteArray(0), fake.stored("empty.bin"))
        assertEquals(listOf(0L), progressValues)
    }

    @Test
    fun readRangeHandles206FullBodyFallback416AndEmptyRange() {
        val data = ByteArray(256) { it.toByte() }
        backend.writeIfMatch("range.bin", data, null)

        assertContentEquals(data.copyOfRange(10, 30), backend.readRange("range.bin", 10, 20))
        val ranged = fake.requestLog().filter { it.method == "GET" && it.rawPath == "/test-bucket/range.bin" }
        assertEquals("bytes=10-29", ranged.first().header("Range"))

        // range extending past the end is clipped
        assertContentEquals(data.copyOfRange(200, 256), backend.readRange("range.bin", 200, 100))
        // offset past the end -> 416 -> empty
        assertTrue(backend.readRange("range.bin", 1000, 10).isEmpty())
        // zero length returns empty without touching the network
        val before = fake.requestLog().size
        assertTrue(backend.readRange("range.bin", 0, 0).isEmpty())
        assertEquals(before, fake.requestLog().size)

        // server ignoring Range (200 full body) is sliced client-side
        fake.ignoreRange = true
        assertContentEquals(data.copyOfRange(10, 30), backend.readRange("range.bin", 10, 20))
        assertTrue(backend.readRange("range.bin", 1000, 10).isEmpty())
        fake.ignoreRange = false

        assertFailsWith<IOException> { backend.readRange("missing.bin", 0, 10) }
    }

    @Test
    fun downloadWritesTargetAtomicallyAndFailsOnMissing(@TempDir tmp: Path) {
        val data = ByteArray(5000) { (it * 7).toByte() }
        backend.writeIfMatch("files/a.bin", data, null)

        val target = tmp.resolve("nested/dir/a.bin")
        backend.download("files/a.bin", target)
        assertContentEquals(data, Files.readAllBytes(target))
        val leftovers = Files.list(target.parent).use { stream -> stream.filter { it != target }.collect(Collectors.toList()) }
        assertTrue(leftovers.isEmpty(), "leftover temp files: $leftovers")

        // overwrite existing target
        val newer = "new content".toByteArray()
        val current = assertNotNull(backend.readSmall("files/a.bin")).etag
        assertIs<CasResult.Ok>(backend.writeIfMatch("files/a.bin", newer, current))
        backend.download("files/a.bin", target)
        assertContentEquals(newer, Files.readAllBytes(target))

        val missing = tmp.resolve("missing.bin")
        assertFailsWith<IOException> { backend.download("nope.bin", missing) }
        assertFalse(Files.exists(missing))
    }

    @Test
    fun objectKeysWithSpecialCharactersAreEncodedOnceAndRoundTrip() {
        val path = "dir/a b+c%&ü.txt"
        val data = "special".toByteArray()
        val result = assertIs<CasResult.Ok>(backend.writeIfMatch(path, data, null))

        assertContentEquals(data, fake.stored(path))
        val put = fake.requestLog().last { it.method == "PUT" }
        assertEquals("/test-bucket/dir/a%20b%2Bc%25%26%C3%BC.txt", put.rawPath)
        assertTrue(put.header("Authorization")!!.contains("/us-east-1/s3/aws4_request"))

        val versioned = assertNotNull(backend.readSmall(path))
        assertContentEquals(data, versioned.bytes)
        assertEquals(result.etag, versioned.etag)
        assertContentEquals(data.copyOfRange(1, 4), backend.readRange(path, 1, 3))

        backend.delete(path)
        assertNull(fake.stored(path))
        assertNull(backend.readSmall(path))
    }

    // ---------------------------------------------------------------- list / delete / quota

    @Test
    fun listPaginatesAndStripsConfiguredPrefix() {
        val prefixed = backendFor("pfx/")
        prefixed.writeIfMatch("a.json", "aa".toByteArray(), null)
        prefixed.writeIfMatch("b.json", "bbb".toByteArray(), null)
        prefixed.writeIfMatch("c.json", "cccc".toByteArray(), null)
        prefixed.writeIfMatch("sub/d.json", "ddddd".toByteArray(), null)
        prefixed.writeIfMatch("sub/e.json", "e".toByteArray(), null)
        backend.writeIfMatch("other.json", "x".toByteArray(), null)
        fake.seed("pfx2/outside.json", "zz".toByteArray())

        val all = prefixed.list("")
        assertEquals(listOf("a.json", "b.json", "c.json", "sub/d.json", "sub/e.json"), all.map { it.path })
        assertEquals(listOf(2L, 3L, 4L, 5L, 1L), all.map { it.size })
        val expectedEtags = listOf("aa", "bbb", "cccc", "ddddd", "e").map { md5Hex(it.toByteArray()) }
        assertEquals(expectedEtags, all.map { it.etag })

        // 5 keys at 2 per page -> 3 ListObjectsV2 calls, the latter two with continuation tokens
        assertEquals(3, fake.listRequestCount())
        assertEquals(2, fake.requestLog().count { it.rawQuery?.contains("continuation-token=") == true })

        // sub-prefix listing: returned paths are still relative to cfg.prefix
        val sub = prefixed.list("sub/")
        assertEquals(listOf("sub/d.json", "sub/e.json"), sub.map { it.path })
        assertEquals(listOf(5L, 1L), sub.map { it.size })

        // special characters are encoded in the query and decoded from the XML
        prefixed.writeIfMatch("we ird/&<>.txt", "ok".toByteArray(), null)
        val special = prefixed.list("we ird/")
        assertEquals(listOf("we ird/&<>.txt"), special.map { it.path })
        assertEquals(2L, special.single().size) // "ok" is two bytes
        assertEquals(md5Hex("ok".toByteArray()), special.single().etag)

        assertTrue(prefixed.list("none/").isEmpty())

        // with an empty cfg.prefix, paths are full keys
        assertEquals(listOf("other.json"), backend.list("other").map { it.path })
        assertEquals(
            listOf("pfx/a.json", "pfx/b.json", "pfx/c.json", "pfx/sub/d.json", "pfx/sub/e.json", "pfx/we ird/&<>.txt"),
            backend.list("pfx/").map { it.path },
        )
        assertEquals(8, backend.list("").size)
    }

    @Test
    fun deleteIsIdempotentAndQuotaSumsPrefixSizes() {
        val prefixed = backendFor("pfx/")
        prefixed.writeIfMatch("a.bin", ByteArray(10), null)
        prefixed.writeIfMatch("b.bin", ByteArray(25), null)
        backend.writeIfMatch("outside.bin", ByteArray(1000), null)

        val quota = prefixed.quota()
        assertEquals(10L shl 30, quota.totalBytes)
        assertEquals(35L, quota.usedBytes)
        assertEquals((10L shl 30) - 35L, quota.freeBytes)

        prefixed.delete("a.bin")
        assertNull(prefixed.readSmall("a.bin"))
        assertNull(fake.stored("pfx/a.bin"))

        // deleting an absent object succeeds whether the server answers 204 or 404
        prefixed.delete("a.bin")
        fake.deleteMissingStatus = 404
        prefixed.delete("never-there.bin")
        assertEquals(3, fake.requestLog().count { it.method == "DELETE" })
        assertEquals(25L, prefixed.quota().usedBytes)

        // a real failure surfaces as IOException
        fake.failNextRequests = 1
        fake.failStatus = 400
        assertFailsWith<IOException> { prefixed.delete("b.bin") }
        assertNotNull(fake.stored("pfx/b.bin"))
    }

    // ---------------------------------------------------------------- time / retries

    @Test
    fun serverTimeParsesDateHeaderAndFallsBackToLocalClock() {
        // The backend sends HEAD to the bucket root.
        assertTrue(backend.serverTimeMillis() > 0)
        val head = fake.requestLog().last { it.method == "HEAD" }
        assertEquals("/test-bucket", head.rawPath)
        assertTrue(head.header("Authorization")!!.startsWith("AWS4-HMAC-SHA256 Credential=testkey/"))

        // A server that returns a fixed RFC 1123 Date header is parsed exactly.
        RawDateServer("Wed, 21 Oct 2015 07:28:00 GMT").use { raw ->
            val timed = S3Backend(
                S3Config(raw.endpoint, "us-east-1", "test-bucket", "", "testkey", "testsecret"),
                http,
            )
            assertEquals(Instant.parse("2015-10-21T07:28:00Z").toEpochMilli(), timed.serverTimeMillis())
        }

        // Unparseable or missing Date header -> local clock.
        for (date in listOf("not a date", null)) {
            RawDateServer(date).use { raw ->
                val timed = S3Backend(
                    S3Config(raw.endpoint, "us-east-1", "test-bucket", "", "testkey", "testsecret"),
                    http,
                )
                val before = System.currentTimeMillis()
                val got = timed.serverTimeMillis()
                val after = System.currentTimeMillis()
                assertTrue(got in before..after, "fallback time $got not within [$before, $after]")
            }
        }

        // Unreachable server -> local clock.
        val freePort = ServerSocket(0).use { it.localPort }
        val offline = S3Backend(
            S3Config("http://127.0.0.1:$freePort", "us-east-1", "test-bucket", "", "testkey", "testsecret"),
            http,
        )
        val b2 = System.currentTimeMillis()
        val got2 = offline.serverTimeMillis()
        val a2 = System.currentTimeMillis()
        // An offset learned from an earlier Date header (whole seconds) may still apply: allow 1 s.
        assertTrue(got2 in (b2 - 1_000)..(a2 + 1_000), "offline fallback time $got2 not within [$b2, $a2] ± 1 s")
    }

    @Test
    fun retriesOn503AndGivesUpAfterFiveServerErrorsWithBackoff() {
        val sleeps = Collections.synchronizedList(mutableListOf<Long>())
        val retrying = backendFor("", sleeper = { sleeps.add(it) })
        assertIs<CasResult.Ok>(retrying.writeIfMatch("retry.bin", "data".toByteArray(), null))
        sleeps.clear()

        fake.failNextRequests = 1
        fake.failStatus = 503
        fake.failRetryAfter = "0"
        val versioned = assertNotNull(retrying.readSmall("retry.bin"))
        assertContentEquals("data".toByteArray(), versioned.bytes)
        assertEquals(listOf(0L), sleeps, "Retry-After: 0 must be honoured")

        val getsBefore = fake.requestLog().count { it.method == "GET" && it.rawPath == "/test-bucket/retry.bin" }
        sleeps.clear()
        fake.failNextRequests = 5
        fake.failStatus = 500
        fake.failRetryAfter = null
        assertFailsWith<IOException> { retrying.readSmall("retry.bin") }
        assertEquals(
            getsBefore + 5,
            fake.requestLog().count { it.method == "GET" && it.rawPath == "/test-bucket/retry.bin" },
        )
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L), sleeps)
    }
}

// ---------------------------------------------------------------- fake S3 server

/** Minimal raw HTTP server that answers one request with a fixed (or absent) Date header. */
private class RawDateServer(private val dateHeader: String?) : AutoCloseable {
    private val socket = ServerSocket(0)
    private val thread = Thread {
        try {
            socket.accept().use { client ->
                val input = client.getInputStream()
                var tail = 0
                while (true) {
                    val b = input.read()
                    if (b < 0) break
                    tail = (tail shl 8) or b
                    if (tail == 0x0D0A0D0A) break
                }
                val response = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    if (dateHeader != null) append("Date: ").append(dateHeader).append("\r\n")
                    append("Content-Length: 0\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                val out = client.getOutputStream()
                out.write(response.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
            }
        } catch (_: Exception) {
            // Socket closed during cleanup.
        }
    }.apply {
        isDaemon = true
        start()
    }

    val endpoint: String get() = "http://127.0.0.1:${socket.localPort}"

    override fun close() {
        runCatching { socket.close() }
        thread.join(2_000)
    }
}

private fun md5Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { String.format(Locale.ROOT, "%02x", it) }

/**
 * In-memory fake of the S3 path-style API used by [S3Backend]: GET/PUT/HEAD/DELETE objects,
 * HEAD bucket, and ListObjectsV2 (at most [pageSize] keys per page with NextContinuationToken).
 * ETags are md5 hex in quotes; If-Match / If-None-Match return [conflictStatus]; Range returns 206.
 */
private class FakeS3(
    private val bucket: String,
    private val accessKeyId: String,
    private val secretAccessKey: String,
) : AutoCloseable {

    data class RecordedRequest(
        val method: String,
        val rawPath: String,
        val rawQuery: String?,
        val headers: Map<String, List<String>>,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]?.firstOrNull()
    }

    private data class Entry(val bytes: ByteArray, val etag: String)

    private val lock = Any()
    private val objects = LinkedHashMap<String, Entry>()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "fake-s3").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val endpoint: String get() = "http://127.0.0.1:${server.address.port}"

    @Volatile var pageSize: Int = 2
    @Volatile var ignoreRange: Boolean = false
    @Volatile var conflictStatus: Int = 412
    @Volatile var deleteMissingStatus: Int = 204
    @Volatile var failNextRequests: Int = 0
    @Volatile var failStatus: Int = 500
    @Volatile var failRetryAfter: String? = null
    @Volatile var lastUploadContentLength: String? = null
    @Volatile var lastUploadTransferEncoding: String? = null

    init {
        // secretAccessKey is accepted for parity with real signing; the fake only checks the credential id.
        check(secretAccessKey.isNotEmpty())
        server.executor = executor
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    fun seed(key: String, bytes: ByteArray) = synchronized(lock) {
        objects[key] = Entry(bytes.copyOf(), md5Hex(bytes))
    }

    fun stored(key: String): ByteArray? = synchronized(lock) { objects[key]?.bytes?.copyOf() }

    fun requestLog(): List<RecordedRequest> = requests.toList()

    fun listRequestCount(): Int = requests.count {
        it.method == "GET" && it.rawPath == "/$bucket" && it.rawQuery?.contains("list-type=2") == true
    }

    // ---------------------------------------------------------------- request dispatch

    private fun handle(exchange: HttpExchange) {
        try {
            // HttpServer adds its own Date header (current time) on every response.
            val method = exchange.requestMethod
            val uri = exchange.requestURI
            val rawPath = uri.rawPath ?: ""
            val rawQuery = uri.rawQuery
            val body = exchange.requestBody.use { it.readBytes() }
            val headerMap = HashMap<String, List<String>>()
            for ((name, values) in exchange.requestHeaders) {
                headerMap[name.lowercase(Locale.ROOT)] = values.toList()
            }
            requests.add(RecordedRequest(method, rawPath, rawQuery, headerMap))

            val injected = synchronized(lock) {
                if (failNextRequests > 0) {
                    failNextRequests--
                    true
                } else {
                    false
                }
            }
            if (injected) {
                val extra = failRetryAfter?.let { mapOf("Retry-After" to it) } ?: emptyMap()
                send(exchange, failStatus, errorXml("InjectedError").toByteArray(StandardCharsets.UTF_8), extra)
                return
            }

            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth == null ||
                !auth.startsWith("AWS4-HMAC-SHA256 Credential=$accessKeyId/") ||
                exchange.requestHeaders.getFirst("x-amz-date") == null ||
                exchange.requestHeaders.getFirst("x-amz-content-sha256") == null
            ) {
                send(exchange, 403, errorXml("AccessDenied").toByteArray(StandardCharsets.UTF_8))
                return
            }

            val decodedPath = percentDecode(rawPath)
            val bucketRoot = "/$bucket"
            if (decodedPath != bucketRoot && !decodedPath.startsWith("$bucketRoot/")) {
                send(exchange, 404, errorXml("NoSuchBucket").toByteArray(StandardCharsets.UTF_8))
                return
            }
            val key = decodedPath.removePrefix(bucketRoot).removePrefix("/")

            if (key.isEmpty()) {
                when {
                    method == "GET" && rawQuery?.contains("list-type=2") == true -> listObjects(exchange, rawQuery)
                    method == "HEAD" -> send(exchange, 200, ByteArray(0), omitBody = true)
                    else -> send(exchange, 400, errorXml("InvalidRequest").toByteArray(StandardCharsets.UTF_8))
                }
                return
            }

            when (method) {
                "GET" -> getObject(exchange, key)
                "HEAD" -> headObject(exchange, key)
                "PUT" -> putObject(exchange, key, body)
                "DELETE" -> deleteObject(exchange, key)
                else -> send(exchange, 405, errorXml("MethodNotAllowed").toByteArray(StandardCharsets.UTF_8))
            }
        } catch (t: Throwable) {
            runCatching {
                send(exchange, 500, errorXml("InternalError").toByteArray(StandardCharsets.UTF_8))
            }
        }
    }

    // ---------------------------------------------------------------- object operations

    private fun getObject(exchange: HttpExchange, key: String) {
        val entry = synchronized(lock) { objects[key] }
        if (entry == null) {
            send(exchange, 404, errorXml("NoSuchKey").toByteArray(StandardCharsets.UTF_8))
            return
        }
        val range = exchange.requestHeaders.getFirst("Range")?.trim()
        if (range != null && !ignoreRange) {
            val match = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range)
            if (match == null) {
                send(exchange, 416, errorXml("InvalidRange").toByteArray(StandardCharsets.UTF_8))
                return
            }
            val start = match.groupValues[1].toLong()
            val end = match.groupValues[2].toLong()
            if (start >= entry.bytes.size || start > end) {
                send(
                    exchange,
                    416,
                    errorXml("InvalidRange").toByteArray(StandardCharsets.UTF_8),
                    mapOf("Content-Range" to "bytes */${entry.bytes.size}"),
                )
                return
            }
            val actualEnd = minOf(end, entry.bytes.size - 1L)
            val slice = entry.bytes.copyOfRange(start.toInt(), (actualEnd + 1).toInt())
            send(
                exchange,
                206,
                slice,
                mapOf(
                    "ETag" to "\"${entry.etag}\"",
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes $start-$actualEnd/${entry.bytes.size}",
                ),
            )
            return
        }
        send(exchange, 200, entry.bytes, mapOf("ETag" to "\"${entry.etag}\"", "Accept-Ranges" to "bytes"))
    }

    private fun headObject(exchange: HttpExchange, key: String) {
        val entry = synchronized(lock) { objects[key] }
        if (entry == null) {
            send(exchange, 404, ByteArray(0), omitBody = true)
        } else {
            send(exchange, 200, ByteArray(0), mapOf("ETag" to "\"${entry.etag}\""), omitBody = true)
        }
    }

    private fun putObject(exchange: HttpExchange, key: String, body: ByteArray) {
        val ifMatch = exchange.requestHeaders.getFirst("If-Match")
        val ifNoneMatch = exchange.requestHeaders.getFirst("If-None-Match")
        val conflict = synchronized(lock) {
            val existing = objects[key]
            when {
                ifMatch != null -> existing == null || existing.etag != ifMatch.trim().trim('"')
                ifNoneMatch != null -> ifNoneMatch.trim() == "*" && existing != null
                else -> false
            }
        }
        if (conflict) {
            send(exchange, conflictStatus, errorXml("PreconditionFailed").toByteArray(StandardCharsets.UTF_8))
            return
        }
        val etag = md5Hex(body)
        synchronized(lock) { objects[key] = Entry(body.copyOf(), etag) }
        lastUploadContentLength = exchange.requestHeaders.getFirst("Content-Length")
        lastUploadTransferEncoding = exchange.requestHeaders.getFirst("Transfer-Encoding")
        send(exchange, 200, ByteArray(0), mapOf("ETag" to "\"$etag\""))
    }

    private fun deleteObject(exchange: HttpExchange, key: String) {
        val existed = synchronized(lock) { objects.remove(key) != null }
        val status = if (existed) 204 else deleteMissingStatus
        val body = if (status == 204) ByteArray(0) else errorXml("NoSuchKey").toByteArray(StandardCharsets.UTF_8)
        send(exchange, status, body)
    }

    // ---------------------------------------------------------------- ListObjectsV2

    private fun listObjects(exchange: HttpExchange, rawQuery: String) {
        val params = parseQuery(rawQuery)
        val prefix = params["prefix"] ?: ""
        val start = params["continuation-token"]?.toIntOrNull() ?: 0
        val maxKeys = pageSize.coerceAtLeast(1)
        val all = synchronized(lock) {
            objects.entries
                .filter { it.key.startsWith(prefix) }
                .sortedBy { it.key }
                .map { Triple(it.key, it.value.bytes.size.toLong(), it.value.etag) }
        }
        val page = all.drop(start).take(maxKeys)
        val nextIndex = start + page.size
        val truncated = nextIndex < all.size
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<ListBucketResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">")
            append("<Name>").append(xmlEscape(bucket)).append("</Name>")
            append("<Prefix>").append(xmlEscape(prefix)).append("</Prefix>")
            append("<KeyCount>").append(page.size).append("</KeyCount>")
            append("<MaxKeys>").append(maxKeys).append("</MaxKeys>")
            append("<IsTruncated>").append(truncated).append("</IsTruncated>")
            if (truncated) {
                append("<NextContinuationToken>").append(nextIndex).append("</NextContinuationToken>")
            }
            for ((key, size, etag) in page) {
                append("<Contents>")
                append("<Key>").append(xmlEscape(key)).append("</Key>")
                append("<LastModified>2026-01-01T00:00:00.000Z</LastModified>")
                append("<ETag>&quot;").append(etag).append("&quot;</ETag>")
                append("<Size>").append(size).append("</Size>")
                append("<StorageClass>STANDARD</StorageClass>")
                append("</Contents>")
            }
            append("</ListBucketResult>")
        }
        send(exchange, 200, xml.toByteArray(StandardCharsets.UTF_8), mapOf("Content-Type" to "application/xml"))
    }

    // ---------------------------------------------------------------- helpers

    private fun send(
        exchange: HttpExchange,
        status: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap(),
        omitBody: Boolean = false,
    ) {
        for ((name, value) in headers) exchange.responseHeaders.set(name, value)
        val noBody = omitBody || exchange.requestMethod == "HEAD" || status == 204 || status == 304
        if (noBody) {
            exchange.sendResponseHeaders(status, -1)
        } else {
            exchange.sendResponseHeaders(status, if (body.isEmpty()) 0L else body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
    }

    private fun errorXml(code: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>$code</Code><Message>fake s3 $code</Message></Error>"

    private fun xmlEscape(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            val name = percentDecode(if (eq >= 0) part.substring(0, eq) else part)
            val value = percentDecode(if (eq >= 0) part.substring(eq + 1) else "")
            out[name] = value
        }
        return out
    }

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
