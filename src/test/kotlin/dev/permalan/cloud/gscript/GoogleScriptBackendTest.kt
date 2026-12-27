// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gscript

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.Transport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleScriptBackendTest {

    @field:TempDir
    lateinit var tempDir: Path

    private lateinit var bridge: FakeGoogleScriptBridge
    private val sleepCalls = mutableListOf<Long>()

    @BeforeEach
    fun setUp() {
        bridge = FakeGoogleScriptBridge()
        sleepCalls.clear()
    }

    @AfterEach
    fun tearDown() {
        bridge.close()
    }

    private fun backend(): GoogleScriptBackend = GoogleScriptBackend(
        execUrl = bridge.execUrl,
        sleeper = { sleepCalls.add(it) },
    )

    private fun directBackend(): GoogleScriptBackend = GoogleScriptBackend(
        execUrl = bridge.execUrl,
        driveApiBase = "http://127.0.0.1:${bridge.port}/files",
        driveUploadBase = "http://127.0.0.1:${bridge.port}/upload/files",
        sleeper = { sleepCalls.add(it) },
    )

    @Test
    fun putGetRangeDownloadRoundTrip() {
        val b = backend()
        assertEquals("gscript", b.id)
        assertEquals(8L shl 20, b.maxBlobBytes)
        assertEquals(6, b.uploadParallelism)

        val payload = ByteArray(10_000) { ((it * 17 + 3) % 256).toByte() }
        val srcFile = tempDir.resolve("source.bin")
        Files.write(srcFile, payload)

        val reportedProgress = mutableListOf<Long>()
        b.upload("worlds/w1/packs/1-0.pack", srcFile) { reportedProgress.add(it) }
        assertEquals(listOf(payload.size.toLong()), reportedProgress)

        assertContentEquals(payload.copyOfRange(0, 64), b.readRange("worlds/w1/packs/1-0.pack", 0L, 64))
        assertContentEquals(payload.copyOfRange(1234, 2234), b.readRange("worlds/w1/packs/1-0.pack", 1234L, 1000))
        assertContentEquals(payload.copyOfRange(9900, 10000), b.readRange("worlds/w1/packs/1-0.pack", 9900L, 500))
        assertContentEquals(ByteArray(0), b.readRange("worlds/w1/packs/1-0.pack", 0L, 0))

        val downloadTarget = tempDir.resolve("nested/dir/downloaded.pack")
        b.download("worlds/w1/packs/1-0.pack", downloadTarget)
        assertContentEquals(payload, Files.readAllBytes(downloadTarget))
    }

    @Test
    fun readAbsentAndExistingRoundTrip() {
        val b = backend()
        assertNull(b.readSmall("worlds/w1/missing.json"))

        val payload = """{"hello":"world"}""".toByteArray(StandardCharsets.UTF_8)
        val ok = b.writeIfMatch("worlds/w1/meta.json", payload, null)
        assertIs<CasResult.Ok>(ok)

        val read = b.readSmall("worlds/w1/meta.json")!!
        assertEquals(ok.etag, read.etag)
        assertContentEquals(payload, read.bytes)
    }

    @Test
    fun casCreateConflictAndUpdate() {
        val b = backend()
        val path = "worlds/w1/lease.json"

        val created = b.writeIfMatch(path, "v1".toByteArray(), null)
        assertIs<CasResult.Ok>(created)
        val etag1 = created.etag

        val secondCreate = b.writeIfMatch(path, "v2".toByteArray(), null)
        assertEquals(CasResult.Conflict(etag1), secondCreate)

        val staleUpdate = b.writeIfMatch(path, "v3".toByteArray(), "wrong-etag")
        assertEquals(CasResult.Conflict(etag1), staleUpdate)

        val updated = b.writeIfMatch(path, "v4".toByteArray(), etag1)
        assertIs<CasResult.Ok>(updated)
        assertNotEquals(etag1, updated.etag)
        assertContentEquals("v4".toByteArray(), b.readSmall(path)!!.bytes)

        val missingUpdate = b.writeIfMatch("worlds/w1/nope.json", "x".toByteArray(), etag1)
        assertEquals(CasResult.Conflict(null), missingUpdate)
    }

    @Test
    fun listAndDelete() {
        val b = backend()
        val f1 = Files.write(tempDir.resolve("a.bin"), byteArrayOf(1, 2, 3))
        val f2 = Files.write(tempDir.resolve("b.bin"), byteArrayOf(4, 5, 6, 7))
        val f3 = Files.write(tempDir.resolve("c.bin"), byteArrayOf(8))

        b.upload("worlds/w1/packs/a.pack", f1)
        b.upload("worlds/w1/packs/b.pack", f2)
        b.upload("worlds/w1/packs/sub/c.pack", f3)
        b.writeIfMatch("worlds/w1/manifest.json", "{}".toByteArray(), null)

        val listed = b.list("worlds/w1/packs").associateBy { it.path }
        assertEquals(setOf("worlds/w1/packs/a.pack", "worlds/w1/packs/b.pack"), listed.keys)
        assertEquals(3L, listed["worlds/w1/packs/a.pack"]!!.size)
        assertEquals(4L, listed["worlds/w1/packs/b.pack"]!!.size)

        b.delete("worlds/w1/packs/a.pack")
        b.delete("worlds/w1/packs/does-not-exist.pack")

        val afterDelete = b.list("worlds/w1/packs").map { it.path }
        assertEquals(listOf("worlds/w1/packs/b.pack"), afterDelete)
        assertNull(b.readSmall("worlds/w1/packs/a.pack"))
    }

    @Test
    fun quotaReportsTotalAndUsed() {
        val b = backend()
        bridge.totalQuota = 10_000_000L
        val file = Files.write(tempDir.resolve("q.bin"), ByteArray(1234))
        b.upload("worlds/w1/q.bin", file)

        val q = b.quota()
        assertEquals(Quota(totalBytes = 10_000_000L, usedBytes = 1234L), q)
        assertEquals(10_000_000L - 1234L, q.freeBytes)
    }

    @Test
    fun leaseManagerAcquireAndSecondHolderGetsHeldBy() {
        val b = backend()
        bridge.clockOffsetMillis = 60_000L

        val holderA = Holder("id-a", "Alice")
        val holderB = Holder("id-b", "Bob")
        val m1 = LeaseManager(b, "worlds/w1/lease.json", holderA)
        val m2 = LeaseManager(b, "worlds/w1/lease.json", holderB)

        val r1 = m1.tryAcquire(listOf(Transport("lan", "127.0.0.1:25565")), "mods1", "1.21.1")
        assertIs<AcquireResult.Acquired>(r1)
        assertEquals(holderA, r1.lease.holder)

        val pingCallsBefore = bridge.pingCount.get()
        val serverNow = b.serverTimeMillis()
        assertTrue(
            abs((serverNow - System.currentTimeMillis()) - 60_000L) < 5_000L,
            "expected ~60s skew, got ${serverNow - System.currentTimeMillis()}",
        )
        assertEquals(pingCallsBefore, bridge.pingCount.get(), "serverTimeMillis should use 10-min cache")

        val r2 = m2.tryAcquire(listOf(Transport("lan", "127.0.0.1:25566")), "mods1", "1.21.1")
        assertIs<AcquireResult.HeldBy>(r2)
        assertEquals(holderA, r2.lease.holder)
    }

    @Test
    fun bridgeJsonErrorThrowsWithoutRetry() {
        val b = backend()
        bridge.forcedJsonError = "x"

        val err = assertFailsWith<IOException> {
            b.readSmall("worlds/w1/any.json")
        }
        assertEquals("Google bridge: x", err.message)
        assertEquals(1, bridge.execCallCount.get())
        assertTrue(sleepCalls.isEmpty())
    }

    @Test
    fun htmlResponseThrowsAnyoneHintWithoutRetry() {
        val b = backend()
        bridge.returnHtml = true

        val err = assertFailsWith<IOException> {
            b.quota()
        }
        assertTrue(
            err.message?.contains("Anyone") == true,
            "expected 'Anyone' in error message, got: ${err.message}",
        )
        assertEquals(1, bridge.execCallCount.get())
        assertTrue(sleepCalls.isEmpty())
    }

    @Test
    fun retriesOn5xxAnd429ButNeverRetriesCas() {
        val b = backend()
        b.writeIfMatch("worlds/w1/k.txt", "ok".toByteArray(), null)
        bridge.execCallCount.set(0)

        bridge.failStatuses.add(503)
        bridge.failStatuses.add(429)
        val read = b.readSmall("worlds/w1/k.txt")!!
        assertContentEquals("ok".toByteArray(), read.bytes)
        assertEquals(3, bridge.execCallCount.get())
        assertEquals(listOf(1_000L, 3_000L), sleepCalls)

        sleepCalls.clear()
        bridge.execCallCount.set(0)
        bridge.failStatuses.add(503)
        assertFailsWith<IOException> {
            b.writeIfMatch("worlds/w1/k.txt", "next".toByteArray(), read.etag)
        }
        assertEquals(1, bridge.execCallCount.get())
        assertTrue(sleepCalls.isEmpty())
    }

    @Test
    fun directUploadReadRangeAndDownloadRoundTrip() {
        bridge.directEnabled = true
        val b = directBackend()

        val big = ByteArray((2 shl 20) + 100_000) { ((it * 31 + 7) % 256).toByte() }
        val small = ByteArray(10_000) { ((it * 17 + 3) % 256).toByte() }
        val bigFile = tempDir.resolve("big.bin")
        val smallFile = tempDir.resolve("small.bin")
        Files.write(bigFile, big)
        Files.write(smallFile, small)

        val progress = mutableListOf<Long>()
        b.upload("worlds/w1/packs/big.pack", bigFile) { progress.add(it) }
        assertEquals(listOf(big.size.toLong()), progress)
        assertEquals(0, bridge.registerCount.get(), "upload must batch register for a later flush")
        assertEquals(0, bridge.putCount.get(), "direct upload of > 1 MiB must not use the put op")

        // The next CAS/read flushes the pending registrations with a single register call.
        assertIs<CasResult.Ok>(b.writeIfMatch("worlds/w1/manifests/1.json", "{}".toByteArray(), null))
        assertEquals(1, bridge.registerCount.get())

        val path = "worlds/w1/packs/big.pack"
        assertContentEquals(big.copyOfRange(0, 1000), b.readRange(path, 0L, 1000))
        assertContentEquals(big.copyOfRange(150_000, 151_234), b.readRange(path, 150_000L, 1234))
        assertContentEquals(
            big.copyOfRange(big.size - 500, big.size),
            b.readRange(path, (big.size - 500).toLong(), 500),
        )

        val bigTarget = tempDir.resolve("out/big.pack")
        b.download(path, bigTarget)
        assertContentEquals(big, Files.readAllBytes(bigTarget))
        assertEquals(1, bridge.registerCount.get(), "register must be flushed only once")

        val smallPath = "worlds/w1/small.json"
        b.upload(smallPath, smallFile) { }
        assertEquals(1, bridge.putCount.get(), "files <= 1 MiB must use the bridge put op even in direct mode")
        val smallTarget = tempDir.resolve("out/small.json")
        b.download(smallPath, smallTarget)
        assertContentEquals(small, Files.readAllBytes(smallTarget))
        assertEquals(1, bridge.putCount.get())
    }

    @Test
    fun registerFlushFailureKeepsEntriesPending() {
        bridge.directEnabled = true
        val b = directBackend()

        val big = ByteArray((1 shl 20) + 1) { ((it * 29 + 11) % 256).toByte() }
        val bigFile = tempDir.resolve("big.bin")
        Files.write(bigFile, big)
        b.upload("worlds/w1/packs/big.pack", bigFile) { }
        assertEquals(0, bridge.registerCount.get())

        repeat(4) { bridge.failStatuses.add(503) } // register is a quick op: 4 attempts
        assertFailsWith<IOException> {
            b.writeIfMatch("worlds/w1/manifests/1.json", "{}".toByteArray(), null)
        }
        assertEquals(0, bridge.registerCount.get())

        val read = b.readSmall("worlds/w1/manifests/1.json")
        assertEquals(1, bridge.registerCount.get(), "pending registration must be flushed on the next op")
        assertNull(read)
    }

    @Test
    fun legacyBridgeWithoutTokenOpFallsBackToPutAndGet() {
        val b = backend() // directEnabled=false: the token op answers "op desconocida"

        val payload = ByteArray(10_000) { ((it * 17 + 3) % 256).toByte() }
        val src = tempDir.resolve("legacy.bin")
        Files.write(src, payload)
        b.upload("worlds/w1/packs/legacy.pack", src) { }
        assertContentEquals(payload.copyOfRange(0, 100), b.readRange("worlds/w1/packs/legacy.pack", 0L, 100))

        val target = tempDir.resolve("out/legacy.pack")
        b.download("worlds/w1/packs/legacy.pack", target)
        assertContentEquals(payload, Files.readAllBytes(target))

        assertTrue(bridge.putCount.get() >= 1, "legacy fallback must use the put op")
        assertEquals(1, bridge.tokenCount.get(), "after the first 'op desconocida', token must not be requested again")
    }

    @Test
    fun downloadUnauthorizedTriggersSingleTokenRefresh() {
        bridge.directEnabled = true
        val b = directBackend()

        val payload = ByteArray((2 shl 20) + 10_000) { ((it * 13 + 5) % 256).toByte() }
        val src = tempDir.resolve("auth.bin")
        Files.write(src, payload)
        b.upload("worlds/w1/packs/auth.pack", src) { }
        val tokensAfterUpload = bridge.tokenCount.get()

        bridge.driveFailAuthRemaining.set(1)
        val target = tempDir.resolve("out/auth.pack")
        b.download("worlds/w1/packs/auth.pack", target)
        assertContentEquals(payload, Files.readAllBytes(target))
        assertEquals(tokensAfterUpload + 1, bridge.tokenCount.get(), "expected exactly one token refresh on 401")
    }

    @Test
    fun downloadReportsBytesPerSliceAndOnceForSmallFiles() {
        bridge.directEnabled = true
        val b = directBackend()

        // > 2 MiB and + 10 000 bytes: three DOWNLOAD_SLICE-sized ranges fetched in parallel.
        val big = ByteArray((2 shl 21) + 10_000) { ((it * 7 + 1) % 256).toByte() }
        val bigSrc = tempDir.resolve("stream.bin")
        Files.write(bigSrc, big)
        b.upload("worlds/w1/packs/stream.pack", bigSrc) { }
        val bigDeltas = CopyOnWriteArrayList<Long>()
        val bigTarget = tempDir.resolve("out/stream.pack")
        b.download("worlds/w1/packs/stream.pack", bigTarget) { bigDeltas.add(it) }
        assertContentEquals(big, Files.readAllBytes(bigTarget))
        assertEquals(3, bigDeltas.size, "expected one delta per slice: $bigDeltas")
        assertEquals(big.size.toLong(), bigDeltas.sum())
        assertTrue(bigDeltas.all { it > 0L })

        // Below the slice size: a single request reports the whole file once.
        val small = ByteArray(10_000) { ((it * 3) % 256).toByte() }
        val smallSrc = tempDir.resolve("small.bin")
        Files.write(smallSrc, small)
        b.upload("worlds/w1/packs/small.pack", smallSrc) { }
        val smallDeltas = CopyOnWriteArrayList<Long>()
        val smallTarget = tempDir.resolve("out/small.pack")
        b.download("worlds/w1/packs/small.pack", smallTarget) { smallDeltas.add(it) }
        assertContentEquals(small, Files.readAllBytes(smallTarget))
        assertEquals(listOf(small.size.toLong()), smallDeltas.toList())
    }

    @Test
    fun listQuickUsesDriveApiInDirectModeAndFallsBackOtherwise() {
        bridge.directEnabled = true
        val direct = directBackend()
        val f1 = Files.write(tempDir.resolve("a.json"), byteArrayOf(1, 2, 3))
        val f2 = Files.write(tempDir.resolve("b.json"), ByteArray(5) { 7 })
        direct.upload("p2p/c1/req/a.json", f1) { }
        direct.upload("p2p/c1/req/b.json", f2) { }

        val listed = direct.listQuick("p2p/c1/req").associateBy { it.path }
        assertEquals(setOf("p2p/c1/req/a.json", "p2p/c1/req/b.json"), listed.keys)
        assertEquals(3L, listed["p2p/c1/req/a.json"]!!.size)
        assertEquals(5L, listed["p2p/c1/req/b.json"]!!.size)
        assertEquals("dv1", listed["p2p/c1/req/a.json"]!!.etag)

        bridge.directEnabled = false
        val legacy = backend()
        legacy.upload("p2p/c1/req/a.json", f1) { }
        legacy.upload("p2p/c1/req/b.json", f2) { }
        val expected = legacy.list("p2p/c1/req")
        assertTrue(expected.isNotEmpty())
        assertEquals(expected, legacy.listQuick("p2p/c1/req"))
    }

    /** Downloads [count] packs with the parallelism WorldDownloader uses. */
    private fun downloadPacks(b: GoogleScriptBackend, count: Int) {
        val pool = Executors.newFixedThreadPool(b.uploadParallelism)
        try {
            (0 until count).map { i ->
                pool.submit {
                    val target = tempDir.resolve("got/$i.pack")
                    b.download("worlds/w1/packs/$i.pack", target) { }
                    assertContentEquals(ByteArray(100 + i) { i.toByte() }, Files.readAllBytes(target))
                }
            }.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Uploads [count] packs and lists them once, which also sends the pending registrations. */
    private fun uploadPacks(b: GoogleScriptBackend, count: Int) {
        for (i in 0 until count) {
            val src = Files.write(tempDir.resolve("src-$i.pack"), ByteArray(100 + i) { i.toByte() })
            b.upload("worlds/w1/packs/$i.pack", src) { }
        }
        b.list("worlds/w1/packs")
    }

    @Test
    fun downloadingManyPacksNeverAsksTheBridgePerPack() {
        bridge.directEnabled = true
        bridge.drivePageSize = 7 // several result pages
        uploadPacks(directBackend(), 30)

        val guest = directBackend() // a client that did not upload them: nothing cached
        bridge.opCounts.clear()
        assertEquals(30, guest.list("worlds/w1/packs/").size)
        downloadPacks(guest, 30)
        assertEquals(0, bridge.opCounts["list"] ?: 0, "bridge list calls")
        assertEquals(0, bridge.opCounts["locate"] ?: 0, "bridge locate calls")
    }

    @Test
    fun downloadingManyPacksWithoutListingFirstListsOnce() {
        bridge.directEnabled = true
        uploadPacks(directBackend(), 12)
        bridge.driveListCount.set(0)
        downloadPacks(directBackend(), 12)
        assertEquals(1, bridge.driveListCount.get())
    }

    @Test
    fun anOldBridgeListsThePacksOnceForAWholeDownload() {
        bridge.directEnabled = false
        uploadPacks(backend(), 12)
        bridge.opCounts.clear()
        downloadPacks(backend(), 12)
        assertEquals(1, bridge.opCounts["list"])
    }

    private val bigManifest = ByteArray(3 shl 20) { ((it * 13 + 5) % 251).toByte() }

    @Test
    fun aBigManifestNeverTravelsThroughTheBridge() {
        bridge.directEnabled = true
        val b = directBackend()
        val path = "worlds/w1/manifests/60.json"

        val created = assertIs<CasResult.Ok>(b.writeIfMatch(path, bigManifest, null))
        assertTrue(bridge.largestCasBytes.get() < 100, "bridge got ${bridge.largestCasBytes.get()} bytes")

        // Another client reads it whole, without the bridge's slow `read`.
        bridge.opCounts.clear()
        val read = directBackend().readSmall(path)!!
        assertContentEquals(bigManifest, read.bytes)
        assertEquals(created.etag, read.etag)
        assertEquals(0, bridge.opCounts["read"] ?: 0)

        // Still create-only: a second host with the same generation loses and changes nothing.
        assertIs<CasResult.Conflict>(directBackend().writeIfMatch(path, ByteArray(2 shl 20), null))
        assertContentEquals(bigManifest, directBackend().readSmall(path)!!.bytes)
    }

    @Test
    fun aFailedBigManifestLeavesNoPlaceholder() {
        bridge.directEnabled = true
        bridge.failResumable = 503
        val path = "worlds/w1/manifests/61.json"
        assertFailsWith<IOException> { directBackend().writeIfMatch(path, bigManifest, null) }
        assertNull(directBackend().readSmall(path))
    }

    @Test
    fun aBigManifestFallsBackToTheBridgeWhenDriveRefusesIt() {
        bridge.directEnabled = true
        bridge.failResumable = 403
        val path = "worlds/w1/manifests/62.json"
        assertIs<CasResult.Ok>(directBackend().writeIfMatch(path, bigManifest, null))
        assertContentEquals(bigManifest, directBackend().readSmall(path)!!.bytes)
    }

    @Test
    fun aMissingManifestReadsAsAbsent() {
        bridge.directEnabled = true
        assertNull(directBackend().readSmall("worlds/w1/manifests/99.json"))
    }

    // ---------------------------------------------------------------- fake Apps Script bridge

    private class FakeGoogleScriptBridge : AutoCloseable {
        private val lock = Any()
        private val files = HashMap<String, ByteArray>()
        private val etags = HashMap<String, String>()
        private val pendingResults = ConcurrentHashMap<String, String>()
        private val gson = GsonBuilder().serializeNulls().create()

        val execCallCount = AtomicInteger(0)
        val pingCount = AtomicInteger(0)
        val failStatuses = ConcurrentLinkedQueue<Int>()
        val putCount = AtomicInteger(0)
        val tokenCount = AtomicInteger(0)
        val registerCount = AtomicInteger(0)
        val driveFailAuthRemaining = AtomicInteger(0)

        @Volatile var totalQuota: Long = 15L shl 30
        @Volatile var clockOffsetMillis: Long = 0L
        @Volatile var forcedJsonError: String? = null
        @Volatile var returnHtml: Boolean = false
        @Volatile var directEnabled: Boolean = false

        @Volatile var drivePageSize: Int = 1000
        val opCounts = ConcurrentHashMap<String, Int>()
        val driveListCount = AtomicInteger(0)
        val largestCasBytes = AtomicInteger(0)
        /** HTTP status every resumable upload gets, or 0 to accept them. */
        @Volatile var failResumable: Int = 0

        private val driveFiles = ConcurrentHashMap<String, ByteArray>()
        private val pathToId = ConcurrentHashMap<String, String>()
        private val dirToId = ConcurrentHashMap<String, String>()
        private val driveIdCounter = AtomicInteger(0)

        private val executor = Executors.newCachedThreadPool { r ->
            Thread(r, "fake-gscript").apply { isDaemon = true }
        }
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        val execUrl: String get() = "http://127.0.0.1:${server.address.port}/exec"
        val port: Int get() = server.address.port

        init {
            server.executor = executor
            server.createContext("/exec") { exchange -> handleExec(exchange) }
            server.createContext("/r/") { exchange -> handleResult(exchange) }
            server.createContext("/files") { exchange -> handleDriveGet(exchange) }
            server.createContext("/upload/files") { exchange -> handleDriveUpload(exchange) }
            server.start()
        }

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }

        private fun handleExec(exchange: HttpExchange) {
            try {
                if (exchange.requestMethod != "POST") {
                    sendText(exchange, 405, "text/plain", "Method Not Allowed")
                    return
                }
                execCallCount.incrementAndGet()
                exchange.requestBody.use { it.readAllBytes() }.let { rawBody ->
                    val forcedStatus = failStatuses.poll()
                    if (forcedStatus != null) {
                        sendText(exchange, forcedStatus, "text/plain", "transient error")
                        return
                    }
                    if (returnHtml) {
                        sendText(exchange, 200, "text/html; charset=utf-8", "<html><body>Sign in</body></html>")
                        return
                    }

                    val responseMap = LinkedHashMap<String, Any?>()
                    val started = System.currentTimeMillis()
                    try {
                        val forced = forcedJsonError
                        if (forced != null) throw IllegalStateException(forced)

                        val req = JsonParser.parseString(String(rawBody, StandardCharsets.UTF_8)).asJsonObject
                        val op = req.get("op").asString
                        opCounts.merge(op, 1, Int::plus)
                        responseMap.putAll(dispatchOp(op, req))
                        responseMap["ok"] = true
                    } catch (e: Throwable) {
                        responseMap.clear()
                        responseMap["ok"] = false
                        responseMap["error"] = e.message ?: e.javaClass.simpleName
                    }
                    responseMap["ms"] = System.currentTimeMillis() - started

                    val id = UUID.randomUUID().toString()
                    pendingResults[id] = gson.toJson(responseMap)
                    exchange.responseHeaders.set("Location", "http://127.0.0.1:${server.address.port}/r/$id")
                    exchange.sendResponseHeaders(302, -1)
                }
            } finally {
                runCatching { exchange.close() }
            }
        }

        private fun handleResult(exchange: HttpExchange) {
            try {
                if (exchange.requestMethod != "GET") {
                    sendText(exchange, 405, "text/plain", "Method Not Allowed")
                    return
                }
                val id = exchange.requestURI.path.removePrefix("/r/")
                val json = pendingResults.remove(id)
                if (json == null) {
                    sendText(exchange, 404, "text/plain", "not found")
                    return
                }
                sendText(exchange, 200, "application/json; charset=utf-8", json)
            } finally {
                runCatching { exchange.close() }
            }
        }

        private fun dispatchOp(op: String, req: com.google.gson.JsonObject): Map<String, Any?> = when (op) {
            "ping" -> {
                pingCount.incrementAndGet()
                val used = synchronized(lock) { files.values.sumOf { it.size.toLong() } }
                mapOf(
                    "time" to (System.currentTimeMillis() + clockOffsetMillis),
                    "used" to used,
                    "total" to totalQuota,
                )
            }
            "put" -> {
                putCount.incrementAndGet()
                val path = normalizePath(req.get("path").asString)
                val bytes = Base64.getDecoder().decode(req.get("data").asString)
                if (directEnabled) {
                    // The real bridge's put writes into Drive and indexes the file, so locate finds it.
                    val id = "drive-${driveIdCounter.incrementAndGet()}"
                    driveFiles[id] = bytes
                    pathToId[path] = id
                } else {
                    synchronized(lock) {
                        files[path] = bytes
                    }
                }
                mapOf("size" to bytes.size)
            }
            "get" -> {
                val path = normalizePath(req.get("path").asString)
                val bytes = synchronized(lock) { files[path]?.copyOf() }
                    ?: throw IllegalStateException("no existe: $path")
                val offsetElem = req.get("offset")
                if (offsetElem == null || offsetElem.isJsonNull) {
                    mapOf("data" to Base64.getEncoder().encodeToString(bytes))
                } else {
                    val offset = offsetElem.asLong
                    val length = req.get("length").asInt
                    if (offset < 0 || offset >= bytes.size.toLong()) {
                        throw IllegalStateException("rango HTTP 416")
                    }
                    val end = minOf(bytes.size.toLong(), offset + length.toLong()).toInt()
                    val slice = bytes.copyOfRange(offset.toInt(), end)
                    mapOf("data" to Base64.getEncoder().encodeToString(slice))
                }
            }
            "read" -> {
                val path = normalizePath(req.get("path").asString)
                synchronized(lock) {
                    val bytes = files[path]
                    if (bytes == null) {
                        mapOf("absent" to true)
                    } else {
                        mapOf(
                            "data" to Base64.getEncoder().encodeToString(bytes),
                            "etag" to (etags[path] ?: "0"),
                        )
                    }
                }
            }
            "cas" -> {
                val path = normalizePath(req.get("path").asString)
                val bytes = Base64.getDecoder().decode(req.get("data").asString)
                largestCasBytes.accumulateAndGet(bytes.size, ::maxOf)
                val expectedElem = req.get("expected")
                val expected = if (expectedElem == null || expectedElem.isJsonNull) null else expectedElem.asString
                synchronized(lock) {
                    val exists = files.containsKey(path)
                    val current = if (exists) (etags[path] ?: "0") else null
                    if (current != expected) {
                        mapOf("conflict" to true, "current" to current)
                    } else {
                        files[path] = bytes
                        val next = ((current?.toLongOrNull() ?: 0L) + 1L).toString()
                        etags[path] = next
                        mapOf("etag" to next)
                    }
                }
            }
            "list" -> {
                val prefix = req.get("prefix")?.takeIf { !it.isJsonNull }?.asString ?: ""
                val prefixParts = splitParts(prefix)
                val listed = synchronized(lock) {
                    files.entries
                        .filter { (p, _) -> splitParts(p).dropLast(1) == prefixParts }
                        .sortedBy { it.key }
                        .map { (p, b) ->
                            mapOf(
                                "path" to p,
                                "size" to b.size.toLong(),
                                "etag" to (etags[p] ?: "0"),
                            )
                        }
                }
                val combined = if (!directEnabled) {
                    listed
                } else {
                    val driveEntries = pathToId.entries.mapNotNull { (p, id) ->
                        val bytes = driveFiles[id] ?: return@mapNotNull null
                        if (splitParts(p).dropLast(1) != prefixParts) return@mapNotNull null
                        mapOf(
                            "path" to p,
                            "size" to bytes.size.toLong(),
                            "etag" to "0",
                        )
                    }
                    (listed + driveEntries).sortedBy { it["path"] as String }
                }
                mapOf("files" to combined)
            }
            "delete" -> {
                val path = normalizePath(req.get("path").asString)
                val deleted = synchronized(lock) {
                    etags.remove(path)
                    files.remove(path) != null
                }
                mapOf("deleted" to deleted)
            }
            "token" -> {
                tokenCount.incrementAndGet()
                if (!directEnabled) throw IllegalArgumentException("op desconocida: $op")
                mapOf("token" to "test-token", "expiresAt" to (System.currentTimeMillis() + 3_600_000L))
            }
            "folder" -> {
                if (!directEnabled) throw IllegalArgumentException("op desconocida: $op")
                val dir = req.get("dir").asString
                mapOf("id" to dirToId.computeIfAbsent(dir) { "folder:$it" })
            }
            "locate" -> {
                if (!directEnabled) throw IllegalArgumentException("op desconocida: $op")
                val ids = LinkedHashMap<String, Any?>()
                for (element in req.get("paths").asJsonArray) {
                    val p = element.asString
                    ids[p] = pathToId[p] ?: synchronized(lock) { if (p in files) casId(p) else null }
                }
                mapOf("ids" to ids)
            }
            "register" -> {
                if (!directEnabled) throw IllegalArgumentException("op desconocida: $op")
                var n = 0
                for (element in req.get("entries").asJsonArray) {
                    val entry = element.asJsonObject
                    pathToId[entry.get("path").asString] = entry.get("id").asString
                    n++
                }
                registerCount.incrementAndGet()
                mapOf("registered" to n)
            }
            else -> throw IllegalArgumentException("op desconocida: $op")
        }

        private fun splitParts(path: String): List<String> =
            path.split('/').filter { it.isNotEmpty() }

        private fun normalizePath(path: String): String {
            val parts = splitParts(path)
            require(parts.isNotEmpty()) { "ruta vacía" }
            return parts.joinToString("/")
        }

        private fun sendText(exchange: HttpExchange, status: Int, contentType: String, body: String) {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", contentType)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        private fun requireDriveAuth(exchange: HttpExchange): Boolean {
            val forced = driveFailAuthRemaining.getAndUpdate { if (it > 0) it - 1 else it }
            if (forced > 0) return false
            return exchange.requestHeaders.getFirst("Authorization") == "Bearer test-token"
        }

        private fun handleDriveGet(exchange: HttpExchange) {
            try {
                if (!requireDriveAuth(exchange)) {
                    sendText(exchange, 401, "text/plain", "unauthorized")
                    return
                }
                if (exchange.requestURI.path == "/files" || exchange.requestURI.path == "/files/") {
                    val q = (exchange.requestURI.rawQuery ?: "")
                        .split('&')
                        .firstOrNull { it.startsWith("q=") }
                        ?.substringAfter("q=")
                        ?.let { java.net.URLDecoder.decode(it, StandardCharsets.UTF_8) }
                        ?: ""
                    val parentId = Regex("'([^']+)' in parents").find(q)?.groupValues?.get(1)
                    val dir = parentId?.removePrefix("folder:")
                    val entries = if (dir == null) emptyList() else pathToId.entries.mapNotNull { (p, id) ->
                        val parts = splitParts(p)
                        if (parts.dropLast(1).joinToString("/") != dir) return@mapNotNull null
                        val bytes = driveFiles[id] ?: return@mapNotNull null
                        mapOf("name" to parts.last(), "size" to bytes.size.toString(), "version" to "1", "id" to id)
                    }.sortedBy { it["name"] }
                    val from = Regex("&pageToken=(\\d+)").find(exchange.requestURI.rawQuery ?: "")?.groupValues?.get(1)?.toInt() ?: 0
                    if (from == 0) driveListCount.incrementAndGet()
                    val answer = LinkedHashMap<String, Any?>()
                    answer["files"] = entries.drop(from).take(drivePageSize)
                    if (from + drivePageSize < entries.size) answer["nextPageToken"] = (from + drivePageSize).toString()
                    val body = gson.toJson(answer).toByteArray(StandardCharsets.UTF_8)
                    exchange.responseHeaders.set("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                    return
                }
                val id = exchange.requestURI.path.removePrefix("/files/")
                val bytes = driveFiles[id] ?: casPath(id)?.let { p -> synchronized(lock) { files[p] } }
                if (bytes == null) {
                    sendText(exchange, 404, "text/plain", "no such drive id: $id")
                    return
                }
                val range = exchange.requestHeaders.getFirst("Range")
                if (range != null) {
                    val match = Regex("bytes=(\\d+)-(\\d+)").find(range)
                    if (match == null) {
                        sendText(exchange, 400, "text/plain", "bad range")
                        return
                    }
                    val start = match.groupValues[1].toLong().toInt()
                    val endInclusive = match.groupValues[2].toLong().toInt()
                    val end = minOf(endInclusive + 1, bytes.size)
                    val slice = bytes.copyOfRange(start, end)
                    exchange.responseHeaders.set("Content-Type", "application/octet-stream")
                    exchange.sendResponseHeaders(206, slice.size.toLong())
                    exchange.responseBody.use { it.write(slice) }
                } else {
                    sendBinary(exchange, 200, bytes)
                }
            } finally {
                runCatching { exchange.close() }
            }
        }

        /** Files written through `cas` live in [files]; their Drive id is their path, in hex. */
        private fun casId(path: String): String = "cas" + path.toByteArray().joinToString("") { "%02x".format(it) }

        private fun casPath(id: String): String? =
            if (id.startsWith("cas")) String(id.drop(3).chunked(2).map { it.toInt(16).toByte() }.toByteArray()) else null

        /** PATCH opens a session for an existing file; PUT on that session replaces its content. */
        private fun handleResumable(exchange: HttpExchange) {
            val body = exchange.requestBody.use { it.readAllBytes() }
            val id = exchange.requestURI.path.substringAfterLast('/')
            if (failResumable != 0) {
                sendText(exchange, failResumable, "text/plain", "no")
            } else if (exchange.requestMethod == "PATCH") {
                if (!requireDriveAuth(exchange)) {
                    sendText(exchange, 401, "text/plain", "unauthorized")
                    return
                }
                exchange.responseHeaders.set("Location", "http://127.0.0.1:$port/upload/files/$id")
                sendText(exchange, 200, "text/plain", "ok")
            } else {
                synchronized(lock) { files[casPath(id)!!] = body }
                sendText(exchange, 200, "application/json", """{"id":"$id","size":"${body.size}"}""")
            }
        }

        private fun handleDriveUpload(exchange: HttpExchange) {
            try {
                if (exchange.requestMethod == "PATCH" || exchange.requestMethod == "PUT") {
                    handleResumable(exchange)
                    return
                }
                if (exchange.requestMethod != "POST") {
                    sendText(exchange, 405, "text/plain", "Method Not Allowed")
                    return
                }
                if (!requireDriveAuth(exchange)) {
                    sendText(exchange, 401, "text/plain", "unauthorized")
                    return
                }
                val raw = exchange.requestBody.use { it.readAllBytes() }
                val contentType = exchange.requestHeaders.getFirst("Content-Type") ?: ""
                val boundary = Regex("boundary=([^;\\s]+)").find(contentType)?.groupValues?.get(1)
                    ?: run {
                        sendText(exchange, 400, "text/plain", "missing boundary")
                        return
                    }
                val partStart =
                    "--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
                val partEnd = "\r\n--$boundary--".toByteArray(Charsets.ISO_8859_1)
                val startIdx = indexOfBytes(raw, partStart)
                val endIdx = if (startIdx < 0) -1 else indexOfBytes(raw, partEnd, startIdx)
                if (startIdx < 0 || endIdx < 0) {
                    sendText(exchange, 400, "text/plain", "malformed multipart body")
                    return
                }
                val fileBytes = raw.copyOfRange(startIdx + partStart.size, endIdx)

                val text = String(raw, Charsets.ISO_8859_1)
                val jsonText = text.substringAfter("\r\n\r\n").substringBefore("\r\n--$boundary")
                val meta = JsonParser.parseString(jsonText.trim()).asJsonObject
                val parents = meta.get("parents")?.takeIf { it.isJsonArray }?.asJsonArray
                val dir = if (parents != null && parents.size() > 0) {
                    parents[0].asString.removePrefix("folder:")
                } else ""
                val name = meta.get("name").asString
                val id = "drive-${driveIdCounter.incrementAndGet()}"
                driveFiles[id] = fileBytes
                pathToId[if (dir.isEmpty()) name else "$dir/$name"] = id

                val body = """{"id":"$id"}""".toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } finally {
                runCatching { exchange.close() }
            }
        }

        private fun sendBinary(exchange: HttpExchange, status: Int, bytes: ByteArray) {
            exchange.responseHeaders.set("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int {
            if (needle.isEmpty()) return from
            outer@ for (i in from..haystack.size - needle.size) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }
    }
}
