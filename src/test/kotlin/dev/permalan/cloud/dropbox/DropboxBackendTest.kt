// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.dropbox

import dev.permalan.cloud.CasResult
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.Transport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.Authenticator
import java.net.CookieHandler
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DropboxBackendTest {

    @field:TempDir
    lateinit var tempDir: Path

    private lateinit var server: FakeDropboxServer
    private val sleepCalls = mutableListOf<Long>()

    @BeforeEach
    fun setUp() {
        server = FakeDropboxServer()
        sleepCalls.clear()
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    private fun backend(
        singleUploadLimitBytes: Long = 150L * 1024 * 1024,
        chunkSizeBytes: Int = 32 * 1024 * 1024,
        http: HttpClient = HttpClient.newHttpClient(),
    ): DropboxBackend = DropboxBackend(
        appKey = FakeDropboxServer.CLIENT_ID,
        refreshToken = "rt-test",
        apiBase = server.baseUrl,
        contentBase = server.baseUrl,
        http = http,
        sleeper = { sleepCalls.add(it) },
        singleUploadLimitBytes = singleUploadLimitBytes,
        chunkSizeBytes = chunkSizeBytes,
    )

    // ---------------------------------------------------------------- CAS

    @Test
    fun casCreateOnlyThenConflictAndUpdate() {
        val b = backend()
        assertEquals("dropbox", b.id)
        assertNull(b.readSmall("w1/lease.json"))

        val first = b.writeIfMatch("w1/lease.json", "v1".toByteArray(), null)
        assertTrue(first is CasResult.Ok, "first: $first")
        val rev1 = first.etag
        assertEquals(rev1, server.storedRev("/w1/lease.json"))

        val second = b.writeIfMatch("w1/lease.json", "v2".toByteArray(), null)
        assertEquals(CasResult.Conflict(rev1), second)

        val stale = b.writeIfMatch("w1/lease.json", "v3".toByteArray(), "stale-rev")
        assertEquals(CasResult.Conflict(rev1), stale)

        val update = b.writeIfMatch("w1/lease.json", "v4".toByteArray(), rev1)
        assertTrue(update is CasResult.Ok, "update: $update")
        val rev2 = update.etag
        assertNotEquals(rev1, rev2)
        assertEquals(rev2, server.storedRev("/w1/lease.json"))

        val read = b.readSmall("w1/lease.json")!!
        assertEquals(rev2, read.etag)
        assertContentEquals("v4".toByteArray(), read.bytes)

        // update on an absent file reports Conflict(null)
        assertEquals(CasResult.Conflict(null), b.writeIfMatch("w1/missing.json", "x".toByteArray(), rev2))
    }

    // ---------------------------------------------------------------- readSmall

    @Test
    fun readSmallAbsentAndRoundTrip() {
        val b = backend()
        assertNull(b.readSmall("no/such/file.bin"))

        val payload = ByteArray(517) { ((it * 31 + 7) % 256).toByte() }
        val ok = b.writeIfMatch("w1/data.bin", payload, null)
        assertTrue(ok is CasResult.Ok, "write: $ok")
        val read = b.readSmall("w1/data.bin")!!
        assertEquals(ok.etag, read.etag)
        assertContentEquals(payload, read.bytes)
        assertEquals(read, b.readSmall("w1/data.bin")!!)

        // non-ASCII path and content survive the ASCII-only Dropbox-API-Arg header
        val unicodePayload = "ñandú ☃".toByteArray(StandardCharsets.UTF_8)
        val uok = b.writeIfMatch("w1/año/ñandú file.bin", unicodePayload, null)
        assertTrue(uok is CasResult.Ok, "unicode write: $uok")
        val uread = b.readSmall("w1/año/ñandú file.bin")!!
        assertEquals(uok.etag, uread.etag)
        assertContentEquals(unicodePayload, uread.bytes)
    }

    // ---------------------------------------------------------------- upload

    @Test
    fun uploadSmallUsesSingleUploadAndReportsProgress() {
        val b = backend(singleUploadLimitBytes = 1024L, chunkSizeBytes = 400)
        val file = tempDir.resolve("small.bin")
        val payload = ByteArray(800) { ((it * 13) % 251).toByte() }
        Files.write(file, payload)

        val progress = mutableListOf<Long>()
        b.upload("w/blobs/small.bin", file) { progress.add(it) }

        assertEquals(listOf(800L), progress)
        assertContentEquals(payload, server.storedBytes("/w/blobs/small.bin"))
        assertContentEquals(payload, b.readSmall("w/blobs/small.bin")!!.bytes)
    }

    @Test
    fun uploadLargeUsesUploadSessionInChunks() {
        val b = backend(singleUploadLimitBytes = 1024L, chunkSizeBytes = 400)
        val file = tempDir.resolve("large.bin")
        val payload = ByteArray(5000) { ((it * 7 + 3) % 253).toByte() }
        Files.write(file, payload)

        val progress = mutableListOf<Long>()
        b.upload("w/blobs/large.bin", file) { progress.add(it) }

        assertContentEquals(payload, server.storedBytes("/w/blobs/large.bin"))
        assertContentEquals(payload, b.readSmall("w/blobs/large.bin")!!.bytes)
        assertEquals(5000L, progress.last())
        assertTrue(progress.zipWithNext().all { (a, c) -> c > a }, "progress not increasing: $progress")
        assertEquals(
            listOf(400L, 800L, 1200L, 1600L, 2000L, 2400L, 2800L, 3200L, 3600L, 4000L, 4400L, 4800L, 5000L),
            progress,
        )
    }

    // ---------------------------------------------------------------- range / download / list / delete / quota

    @Test
    fun readRangeDownloadListDeleteAndQuota() {
        val b = backend()
        b.writeIfMatch("w/manifest.json", ByteArray(300) { (it % 256).toByte() }, null)
        b.writeIfMatch("w/blobs/ab.bin", "0123456789".toByteArray(), null)
        b.writeIfMatch("other/x.txt", "xyz".toByteArray(), null)
        b.writeIfMatch("w/blobs/cd.bin", "abcde".toByteArray(), null)
        b.writeIfMatch("w/extra.txt", "z".toByteArray(), null)

        assertContentEquals("2345".toByteArray(), b.readRange("w/blobs/ab.bin", 2, 4))
        assertContentEquals("789".toByteArray(), b.readRange("w/blobs/ab.bin", 7, 100))
        assertContentEquals(ByteArray(0), b.readRange("w/blobs/ab.bin", 10, 5))
        assertContentEquals(ByteArray(0), b.readRange("w/blobs/ab.bin", 0, 0))

        // A 200 full-body response is sliced client-side.
        server.ignoreRange = true
        assertContentEquals("2345".toByteArray(), b.readRange("w/blobs/ab.bin", 2, 4))
        assertContentEquals("789".toByteArray(), b.readRange("w/blobs/ab.bin", 7, 100))
        assertContentEquals(ByteArray(0), b.readRange("w/blobs/ab.bin", 50, 10))
        server.ignoreRange = false

        // 4 files under w/ => two pages of 2; 5 files total => three pages.
        val wFiles = b.list("w/")
        assertEquals(
            listOf("w/blobs/ab.bin", "w/blobs/cd.bin", "w/extra.txt", "w/manifest.json"),
            wFiles.map { it.path },
        )
        val ab = wFiles.first { it.path == "w/blobs/ab.bin" }
        assertEquals(10L, ab.size)
        assertEquals(server.storedRev("/w/blobs/ab.bin"), ab.etag)
        assertEquals(5, b.list("").size)
        assertEquals(listOf("w/blobs/ab.bin", "w/blobs/cd.bin"), b.list("w/blobs/").map { it.path })
        assertEquals(emptyList(), b.list("missing/"))

        val target = tempDir.resolve("download.bin")
        b.download("w/blobs/ab.bin", target)
        assertContentEquals("0123456789".toByteArray(), Files.readAllBytes(target))
        // Overwriting an existing target works and leaves no temp files behind.
        Files.write(target, "old".toByteArray())
        b.download("w/blobs/cd.bin", target)
        assertContentEquals("abcde".toByteArray(), Files.readAllBytes(target))
        assertEquals(1L, Files.list(tempDir).use { it.count() })

        server.totalQuota = 10_000L
        val q = b.quota()
        assertEquals(10_000L, q.totalBytes)
        assertEquals(300L + 10L + 3L + 5L + 1L, q.usedBytes)
        assertEquals(10_000L - 319L, q.freeBytes)

        b.delete("w/blobs/ab.bin")
        assertNull(b.readSmall("w/blobs/ab.bin"))
        b.delete("w/blobs/ab.bin") // deleting an absent file is not an error
        assertEquals(
            listOf("w/blobs/cd.bin", "w/extra.txt", "w/manifest.json"),
            b.list("w/").map { it.path },
        )
    }

    // ---------------------------------------------------------------- retries / tokens / clock

    @Test
    fun rateLimitedCallsSleepAndRetry() {
        val b = backend()
        b.writeIfMatch("w1/lease.json", "hello".toByteArray(), null)
        sleepCalls.clear()

        server.rateLimitNextRequests(2)
        val v = b.readSmall("w1/lease.json")
        assertNotNull(v)
        assertContentEquals("hello".toByteArray(), v.bytes)
        assertEquals(listOf(0L, 0L), sleepCalls)

        sleepCalls.clear()
        assertNotNull(b.readSmall("w1/lease.json"))
        assertTrue(sleepCalls.isEmpty())
    }

    @Test
    fun rateLimitGivesUpAfterFiveAttempts() {
        val b = backend()
        b.writeIfMatch("w1/lease.json", "hello".toByteArray(), null)
        sleepCalls.clear()

        server.rateLimitNextRequests(10)
        assertFailsWith<IOException> { b.readSmall("w1/lease.json") }
        assertEquals(4, sleepCalls.size)
    }

    @Test
    fun unauthorizedTokenIsRefreshedOnceAndRequestRetried() {
        server.rejectOnceToken = "at-1"
        val b = backend()

        val ok = b.writeIfMatch("w1/lease.json", "data".toByteArray(), null)
        assertTrue(ok is CasResult.Ok, "write: $ok")
        assertEquals(2, server.tokenRequestCount)
        assertContentEquals("data".toByteArray(), server.storedBytes("/w1/lease.json"))

        // The refreshed token is cached: no further token requests.
        assertNotNull(b.readSmall("w1/lease.json"))
        assertEquals(2, server.tokenRequestCount)
    }

    @Test
    fun ioErrorBeforeResponseIsRetriedThenSucceeds() {
        // First send of a content request throws IOException (connection reset); the retry succeeds.
        val b = backend(http = FlakyHttpClient())
        b.writeIfMatch("w1/lease.json", "hello".toByteArray(), null)
        sleepCalls.clear()

        val v = b.readSmall("w1/lease.json")
        assertNotNull(v)
        assertContentEquals("hello".toByteArray(), v.bytes)
        assertEquals(listOf(2_000L), sleepCalls)
        assertEquals(1, b.list("w1/").size) // further requests keep working normally
    }

    /** Delegates to a real client, but the first send of a /2/files/download request fails with an IOException. */
    private class FlakyHttpClient : HttpClient() {
        private val delegate = HttpClient.newHttpClient()
        private val contentSendCount = AtomicInteger(0)

        override fun <T : Any?> send(request: HttpRequest, responseHandler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
            if (request.uri().path.startsWith("/2/files/download") && contentSendCount.incrementAndGet() == 1) {
                throw IOException("connection reset by peer (fake)")
            }
            return delegate.send(request, responseHandler)
        }

        //? if >=1.17 {
        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = delegate.sendAsync(request, responseHandler)

        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = delegate.sendAsync(request, responseHandler, pushPromiseHandler)

        override fun cookieHandler(): Optional<CookieHandler> = delegate.cookieHandler()
        override fun connectTimeout(): Optional<Duration> = delegate.connectTimeout()
        override fun followRedirects(): HttpClient.Redirect = delegate.followRedirects()
        override fun proxy(): Optional<ProxySelector> = delegate.proxy()
        override fun sslContext(): SSLContext = delegate.sslContext()
        override fun sslParameters(): SSLParameters = delegate.sslParameters()
        override fun authenticator(): Optional<Authenticator> = delegate.authenticator()
        override fun version(): HttpClient.Version = delegate.version()
        override fun executor(): Optional<Executor> = delegate.executor()
        //?}
    }

    @Test
    fun serverTimeTracksDateHeaderSkew() {
        // com.sun.net.httpserver always overwrites Date with the current time, so a tiny raw
        // socket server answers with a canned RFC 1123 Date to exercise the skew calculation.
        val fixedMillis = 1_700_000_000_000L
        val fixedDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(fixedMillis), ZoneOffset.UTC),
        )
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { socket ->
            val worker = Thread {
                try {
                    repeat(2) {
                        socket.accept().use { client ->
                            val input = client.getInputStream()
                            val headerText = StringBuilder()
                            while (!headerText.endsWith("\r\n\r\n")) {
                                val byte = input.read()
                                if (byte < 0) break
                                headerText.append(byte.toChar())
                            }
                            val headers = headerText.toString()
                            var remaining = Regex("(?i)content-length:\\s*(\\d+)")
                                .find(headers)?.groupValues?.get(1)?.toInt() ?: 0
                            while (remaining > 0) {
                                val skipped = input.skip(remaining.toLong()).toInt()
                                if (skipped > 0) {
                                    remaining -= skipped
                                } else if (input.read() < 0) {
                                    break
                                } else {
                                    remaining--
                                }
                            }
                            val isTokenRequest = headers.startsWith("POST /oauth2/token ")
                            val status = if (isTokenRequest) "200 OK" else "409 Conflict"
                            val body = if (isTokenRequest) {
                                "{\"access_token\":\"at-109\",\"token_type\":\"bearer\"," +
                                    "\"refresh_token\":\"rt-109\",\"expires_in\":14400}"
                            } else {
                                "{\"error_summary\":\"path/not_found/..\"," +
                                    "\"error\":{\".tag\":\"path\",\"path\":{\".tag\":\"not_found\"}}}"
                            }
                            val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                            val response = "HTTP/1.1 $status\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bodyBytes.size}\r\n" +
                                "Date: $fixedDate\r\n" +
                                "Connection: close\r\n\r\n"
                            val out = client.getOutputStream()
                            out.write(response.toByteArray(StandardCharsets.US_ASCII))
                            out.write(bodyBytes)
                            out.flush()
                        }
                    }
                } catch (_: Exception) {
                    // Connection closed during teardown; ignore.
                }
            }
            worker.isDaemon = true
            worker.start()

            val rawBase = "http://127.0.0.1:${socket.localPort}"
            val b = DropboxBackend(
                appKey = FakeDropboxServer.CLIENT_ID,
                refreshToken = "rt-test",
                apiBase = rawBase,
                contentBase = rawBase,
                sleeper = { sleepCalls.add(it) },
            )
            assertNull(b.readSmall("missing.bin"))
            val estimate = b.serverTimeMillis()
            assertTrue(
                abs(estimate - fixedMillis) < 10_000L,
                "serverTime=$estimate expected ~$fixedMillis",
            )
            worker.join(5000)
        }
    }

    // ---------------------------------------------------------------- LeaseManager race

    @Test
    fun leaseManagerRaceOverDropboxExactlyOneAcquires() {
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        try {
            val transports = listOf(Transport("upnp", "10.0.0.1:5000"))
            val futures = (0 until threads).map { i ->
                pool.submit<AcquireResult> {
                    val self = Holder("id-$i", "Player $i")
                    val m = LeaseManager(backend(), "world/lease.json", self)
                    ready.countDown()
                    start.await()
                    m.tryAcquire(transports, "mods-hash", "1.21.1")
                }
            }
            assertTrue(ready.await(20, TimeUnit.SECONDS))
            start.countDown()
            val results = futures.map { it.get(60, TimeUnit.SECONDS) }

            val acquired = results.filterIsInstance<AcquireResult.Acquired>()
            val heldBy = results.filterIsInstance<AcquireResult.HeldBy>()
            val lost = results.filterIsInstance<AcquireResult.LostRace>()
            assertEquals(1, acquired.size, "results: $results")
            assertEquals(threads, acquired.size + heldBy.size + lost.size, "results: $results")

            val stored = LeaseJson.fromJson(backend().readSmall("world/lease.json")!!.bytes)
            assertEquals(1L, stored.epoch)
            assertEquals(acquired.single().lease, stored)
            for (h in heldBy) assertEquals(stored, h.lease)
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------------------------------------------------------------- DropboxAuth

    @Test
    fun pkceAndAuthorizeUrl() {
        val pkce = newPkce()
        assertEquals(64, pkce.verifier.length)
        assertTrue(pkce.verifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertTrue(pkce.challenge.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertEquals(43, pkce.challenge.length)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(pkce.verifier.toByteArray(StandardCharsets.US_ASCII))
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(digest), pkce.challenge)
        assertNotEquals(pkce.verifier, newPkce().verifier)

        val url = authorizeUrl("my-app-key", pkce, "http://127.0.0.1:53682/callback", "state-xyz")
        assertTrue(url.startsWith("https://www.dropbox.com/oauth2/authorize?"), url)
        assertTrue(url.contains("client_id=my-app-key"), url)
        assertTrue(url.contains("response_type=code"), url)
        assertTrue(url.contains("code_challenge=${pkce.challenge}"), url)
        assertTrue(url.contains("code_challenge_method=S256"), url)
        assertTrue(url.contains("token_access_type=offline"), url)
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A53682%2Fcallback"), url)
        assertTrue(url.contains("state=state-xyz"), url)
    }

    @Test
    fun oauthExchangeCodeAndRefresh() {
        val http = HttpClient.newHttpClient()
        val pkce = newPkce()
        val tokens = exchangeCode(
            http,
            server.baseUrl,
            FakeDropboxServer.CLIENT_ID,
            "the-code",
            pkce,
            "http://127.0.0.1:53682/callback",
        )
        assertEquals("at-1", tokens.accessToken)
        assertEquals("rt-1", tokens.refreshToken)
        assertEquals(14400L, tokens.expiresInSeconds)

        val refreshed = refresh(http, server.baseUrl, FakeDropboxServer.CLIENT_ID, tokens.refreshToken!!)
        assertEquals("at-2", refreshed.accessToken)
        assertEquals(14400L, refreshed.expiresInSeconds)
        assertEquals(2, server.tokenRequestCount)

        assertFailsWith<IOException> {
            refresh(http, server.baseUrl, "wrong-client-id", "rt-1")
        }
    }

    @Test
    fun loopbackReceiverReturnsCode() {
        val port = ServerSocket(0).use { it.localPort }
        LoopbackReceiver(port).use { receiver ->
            val http = HttpClient.newHttpClient()
            val pending = CompletableFuture.supplyAsync { receiver.awaitCode("s1", 5000) }
            val response = http.send(
                HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:$port/callback?code=abc&state=s1"),
                ).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
            )
            assertEquals(200, response.statusCode())
            assertTrue(
                response.body().contains("PermaLAN: ya puedes cerrar esta pestaña y volver a Minecraft."),
                response.body(),
            )
            assertEquals("abc", pending.get(5, TimeUnit.SECONDS))
        }
    }
}
