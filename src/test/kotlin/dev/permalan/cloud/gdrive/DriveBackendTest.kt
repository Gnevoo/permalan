// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import dev.permalan.cloud.CasResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveBackendTest {

    @field:TempDir
    lateinit var tempDir: Path

    private lateinit var server: FakeDriveServer
    private lateinit var broker: FakeDriveBroker
    private var refreshCount = 0
    private val sleepCalls = mutableListOf<Long>()

    @BeforeEach
    fun setUp() {
        server = FakeDriveServer()
        broker = FakeDriveBroker()
        refreshCount = 0
        sleepCalls.clear()
        broker.handler = { req ->
            if (req.method == "POST" && req.path == "/drive/refresh") {
                val n = ++refreshCount
                FakeResponse(200, """{"access_token":"at-$n","expires_in":3600}""")
            } else {
                FakeResponse(404, """{"error":"not_found"}""")
            }
        }
    }

    @AfterEach
    fun tearDown() {
        server.close()
        broker.close()
    }

    private fun newTokenSource(): DriveTokenSource =
        DriveTokenSource("rt-test", DriveBroker(baseUrl = broker.baseUrl))

    private fun backend(
        rootFolderId: String = "root",
        tokenSource: DriveTokenSource = newTokenSource(),
        apiBase: String = server.apiBase,
        uploadBase: String = server.uploadBase,
        sleeper: (Long) -> Unit = { sleepCalls.add(it) },
        settleMs: Long = 0,
    ): DriveBackend = DriveBackend(
        rootFolderId = rootFolderId,
        tokens = tokenSource,
        apiBase = apiBase,
        uploadBase = uploadBase,
        sleeper = sleeper,
        settleMs = settleMs,
    )

    // ---------------------------------------------------------------- CAS

    @Test
    fun casCreateOnlyThenConflictAndUpdate() {
        val b = backend()
        assertEquals("gdrive", b.id)
        assertEquals(32L shl 20, b.maxBlobBytes)
        assertEquals(4, b.uploadParallelism)
        assertNull(b.readSmall("w1/lease.json"))

        val first = b.writeIfMatch("w1/lease.json", "v1".toByteArray(), null)
        assertTrue(first is CasResult.Ok, "first: $first")
        val v1 = first.etag
        assertFalse(v1.startsWith("v:"), "etag should be the write nonce: $v1")
        assertEquals(v1, server.appPropertyOf("lease.json", "plw"))

        val second = b.writeIfMatch("w1/lease.json", "v2".toByteArray(), null)
        assertEquals(CasResult.Conflict(v1), second)

        val stale = b.writeIfMatch("w1/lease.json", "v3".toByteArray(), "stale-version")
        assertEquals(CasResult.Conflict(v1), stale)
        assertContentEquals("v1".toByteArray(), b.readSmall("w1/lease.json")!!.bytes)

        val update = b.writeIfMatch("w1/lease.json", "v4".toByteArray(), v1)
        assertTrue(update is CasResult.Ok, "update: $update")
        val v2 = update.etag
        assertNotEquals(v1, v2)
        assertEquals(v2, server.appPropertyOf("lease.json", "plw"))
        val read = b.readSmall("w1/lease.json")!!
        assertEquals(v2, read.etag)
        assertContentEquals("v4".toByteArray(), read.bytes)
        assertContentEquals("v4".toByteArray(), server.storedBytes("lease.json"))

        // update on an absent file reports Conflict(null)
        assertEquals(CasResult.Conflict(null), b.writeIfMatch("w1/missing.json", "x".toByteArray(), v2))
    }

    @Test
    fun casUpdateWithCurrentVersionSucceedsAndStaleVersionConflicts() {
        val b = backend()
        val created = b.writeIfMatch("w1/cfg.json", "old".toByteArray(), null)
        assertTrue(created is CasResult.Ok, "create: $created")
        val v1 = created.etag

        // The fake now honours fields=: the verify re-read must request everything parseFile reads.
        val updated = b.writeIfMatch("w1/cfg.json", "new".toByteArray(), v1)
        assertTrue(updated is CasResult.Ok, "update: $updated")
        val v2 = updated.etag
        assertNotEquals(v1, v2)
        assertEquals(v2, server.appPropertyOf("cfg.json", "plw"))
        val read = b.readSmall("w1/cfg.json")!!
        assertEquals(v2, read.etag)
        assertContentEquals("new".toByteArray(), read.bytes)
        assertContentEquals("new".toByteArray(), server.storedBytes("cfg.json"))

        val stale = b.writeIfMatch("w1/cfg.json", "stale".toByteArray(), v1)
        assertEquals(CasResult.Conflict(v2), stale)
        assertContentEquals("new".toByteArray(), server.storedBytes("cfg.json"))
        assertContentEquals("new".toByteArray(), b.readSmall("w1/cfg.json")!!.bytes)
    }

    @Test
    fun casCreateLosesToOlderConcurrentFileDuringSettle() {
        var hook: (() -> Unit)? = null
        val sleeper: (Long) -> Unit = { ms ->
            sleepCalls.add(ms)
            hook?.invoke()
            hook = null
        }
        val b = backend(sleeper = sleeper, settleMs = 2_000L)
        var winnerVersion: String? = null
        hook = {
            server.insertOlderFile("wr", "race.json", "winner".toByteArray())
            winnerVersion = server.versionOf("race.json")
        }

        val result = b.writeIfMatch("wr/race.json", "mine".toByteArray(), null)

        assertNotNull(winnerVersion)
        // The injected file has no PermaLAN nonce, so its token falls back to "v:" + version.
        val winnerToken = "v:$winnerVersion"
        assertEquals(CasResult.Conflict(winnerToken), result)
        assertEquals(listOf(2_000L), sleepCalls)
        // Our losing file was removed; only the older writer's file remains.
        assertEquals(1, server.fileCountNamed("race.json"))
        assertContentEquals("winner".toByteArray(), server.storedBytes("race.json"))
        val read = b.readSmall("wr/race.json")!!
        assertEquals(winnerToken, read.etag)
        assertContentEquals("winner".toByteArray(), read.bytes)
    }

    @Test
    fun casUpdateLosesWhenConcurrentWriterChangesNonceDuringSettle() {
        var hook: (() -> Unit)? = null
        val sleeper: (Long) -> Unit = { ms ->
            sleepCalls.add(ms)
            hook?.invoke()
            hook = null
        }
        val b = backend(sleeper = sleeper, settleMs = 2_000L)
        val created = b.writeIfMatch("w1/lease.json", "v1".toByteArray(), null)
        assertTrue(created is CasResult.Ok, "create: $created")
        val v1 = created.etag
        sleepCalls.clear()

        var foreignVersion: String? = null
        hook = {
            foreignVersion = server.setAppProperties("lease.json", mapOf("plw" to "foreign-writer"))
        }
        val result = b.writeIfMatch("w1/lease.json", "v2".toByteArray(), v1)

        assertNotNull(foreignVersion)
        // The foreign writer's appProperties.plw nonce is the conflict's current token.
        assertEquals(CasResult.Conflict("foreign-writer"), result)
        assertEquals(listOf(2_000L), sleepCalls)
    }

    // ---------------------------------------------------------------- CAS with Drive's delayed version bump

    @Test
    fun backToBackCasWritesSucceedDespiteDrivesDelayedVersionBump() {
        server.bumpVersionAfterWrite = true
        val b = backend()

        val first = b.writeIfMatch("w1/lease.json", "v1".toByteArray(), null)
        assertTrue(first is CasResult.Ok, "create: $first")
        val t1 = first.etag

        val second = b.writeIfMatch("w1/lease.json", "v2".toByteArray(), t1)
        assertTrue(second is CasResult.Ok, "second: $second")
        val t2 = second.etag

        val third = b.writeIfMatch("w1/lease.json", "v3".toByteArray(), t2)
        assertTrue(third is CasResult.Ok, "third: $third")

        val read = b.readSmall("w1/lease.json")!!
        assertEquals(third.etag, read.etag)
        assertContentEquals("v3".toByteArray(), read.bytes)
    }

    @Test
    fun readThenCasWriteSucceedsAfterADelayedBump() {
        server.bumpVersionAfterWrite = true
        val b = backend()

        val created = b.writeIfMatch("w1/cfg.json", "v1".toByteArray(), null)
        assertTrue(created is CasResult.Ok, "create: $created")

        val e = b.readSmall("w1/cfg.json")!!.etag
        val updated = b.writeIfMatch("w1/cfg.json", "x".toByteArray(), e)
        assertTrue(updated is CasResult.Ok, "update: $updated")
        assertContentEquals("x".toByteArray(), b.readSmall("w1/cfg.json")!!.bytes)
    }

    @Test
    fun plainUploadIsStampedSoAFollowingCasWriteSucceeds() {
        server.bumpVersionAfterWrite = true
        val b = backend()
        val file = tempDir.resolve("pack.bin")
        Files.write(file, "pack-bytes".toByteArray())
        b.upload("w/blobs/pack.bin", file) {}

        val e = b.readSmall("w/blobs/pack.bin")!!.etag
        assertFalse(e.startsWith("v:"), "upload etag should be a write nonce: $e")
        val updated = b.writeIfMatch("w/blobs/pack.bin", "y".toByteArray(), e)
        assertTrue(updated is CasResult.Ok, "update: $updated")
        assertContentEquals("y".toByteArray(), b.readSmall("w/blobs/pack.bin")!!.bytes)
    }

    @Test
    fun uploadLeavesASingleCopyWhenDuplicatesExist() {
        val b = backend()
        val file = tempDir.resolve("1-0.pack")
        Files.write(file, "first".toByteArray())
        b.upload("w/packs/1-0.pack", file) {}
        // An interrupted earlier create left two more copies with the same name (B48).
        server.insertOlderFile("packs", "1-0.pack", "partial".toByteArray())
        server.insertOlderFile("packs", "1-0.pack", "p".toByteArray())
        assertEquals(3, server.fileCountNamed("1-0.pack"))

        Files.write(file, "complete-pack".toByteArray())
        b.upload("w/packs/1-0.pack", file) {}

        assertEquals(1, server.fileCountNamed("1-0.pack"))
        assertContentEquals("complete-pack".toByteArray(), b.readSmall("w/packs/1-0.pack")!!.bytes)
        assertEquals(listOf("complete-pack".length.toLong()), b.list("w/packs").map { it.size })
    }

    @Test
    fun aRealConcurrentChangeIsStillAConflict() {
        server.bumpVersionAfterWrite = true
        val b = backend()
        val other = backend()

        val created = b.writeIfMatch("w1/lease.json", "v1".toByteArray(), null)
        assertTrue(created is CasResult.Ok, "create: $created")
        val t1 = created.etag

        val second = other.writeIfMatch("w1/lease.json", "v2".toByteArray(), t1)
        assertTrue(second is CasResult.Ok, "second: $second")
        val t2 = second.etag

        val stale = b.writeIfMatch("w1/lease.json", "z".toByteArray(), t1)
        assertEquals(CasResult.Conflict(t2), stale)
        assertContentEquals("v2".toByteArray(), server.storedBytes("lease.json"))
        assertContentEquals("v2".toByteArray(), b.readSmall("w1/lease.json")!!.bytes)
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

        // non-ASCII, apostrophe and backslash in names survive query escaping
        val unicodePayload = "ñandú ☃".toByteArray(StandardCharsets.UTF_8)
        val uok = b.writeIfMatch("w1/año/ñandú's file.bin", unicodePayload, null)
        assertTrue(uok is CasResult.Ok, "unicode write: $uok")
        val uread = b.readSmall("w1/año/ñandú's file.bin")!!
        assertEquals(uok.etag, uread.etag)
        assertContentEquals(unicodePayload, uread.bytes)

        val backPayload = "back".toByteArray()
        val bok = b.writeIfMatch("w1/back\\slash.txt", backPayload, null)
        assertTrue(bok is CasResult.Ok, "backslash write: $bok")
        val bread = b.readSmall("w1/back\\slash.txt")!!
        assertEquals(bok.etag, bread.etag)
        assertContentEquals(backPayload, bread.bytes)
    }

    // ---------------------------------------------------------------- upload

    @Test
    fun uploadSmallCreatesThenOverwritesExisting() {
        val b = backend()
        val file1 = tempDir.resolve("small1.bin")
        val payload1 = ByteArray(800) { ((it * 13) % 251).toByte() }
        Files.write(file1, payload1)
        val progress1 = mutableListOf<Long>()
        b.upload("w/blobs/small.bin", file1) { progress1.add(it) }
        assertEquals(listOf(800L), progress1)
        assertContentEquals(payload1, server.storedBytes("small.bin"))
        val v1 = server.versionOf("small.bin")

        val file2 = tempDir.resolve("small2.bin")
        val payload2 = ByteArray(1200) { ((it * 17 + 5) % 249).toByte() }
        Files.write(file2, payload2)
        val progress2 = mutableListOf<Long>()
        b.upload("w/blobs/small.bin", file2) { progress2.add(it) }
        assertEquals(listOf(1200L), progress2)
        assertContentEquals(payload2, server.storedBytes("small.bin"))
        assertNotEquals(v1, server.versionOf("small.bin"))
        assertEquals(1, server.fileCountNamed("small.bin"))
        assertContentEquals(payload2, b.readSmall("w/blobs/small.bin")!!.bytes)
    }

    @Test
    fun uploadLargeUsesResumableUploadIn8MiBChunks() {
        val b = backend()
        val size = 20 * 1024 * 1024
        val payload = ByteArray(size) { ((it * 13 + 7) % 251).toByte() }
        val file = tempDir.resolve("pack.bin")
        Files.write(file, payload)

        val progress = mutableListOf<Long>()
        b.upload("w/blobs/pack.bin", file) { progress.add(it) }

        val eight = 8L * 1024 * 1024
        assertEquals(listOf(eight, 2 * eight, size.toLong()), progress)
        assertEquals(3, server.requests.count { it.startsWith("PUT /upload-session/") })
        assertContentEquals(payload, server.storedBytes("pack.bin"))

        val remote = b.list("w/blobs/").single { it.path == "w/blobs/pack.bin" }
        assertEquals(size.toLong(), remote.size)
        assertEquals(server.versionOf("pack.bin"), remote.etag)
        val boundary = 8 * 1024 * 1024
        assertContentEquals(
            payload.copyOfRange(boundary - 4, boundary + 4),
            b.readRange("w/blobs/pack.bin", (boundary - 4).toLong(), 8),
        )
        assertContentEquals(
            payload.copyOfRange(size - 4, size),
            b.readRange("w/blobs/pack.bin", (size - 4).toLong(), 8),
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

        // The fake pages 2 entries at a time, so this exercises nextPageToken as well.
        val wFiles = b.list("w/")
        assertEquals(
            listOf("w/blobs/ab.bin", "w/blobs/cd.bin", "w/extra.txt", "w/manifest.json"),
            wFiles.map { it.path },
        )
        val ab = wFiles.first { it.path == "w/blobs/ab.bin" }
        assertEquals(10L, ab.size)
        assertEquals(server.versionOf("ab.bin"), ab.etag)
        assertEquals(wFiles.map { it.path }, b.list("w").map { it.path })
        assertEquals(5, b.list("").size)
        assertEquals(listOf("w/blobs/ab.bin", "w/blobs/cd.bin"), b.list("w/blobs/").map { it.path })
        assertEquals(emptyList<String>(), b.list("missing/").map { it.path })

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
        server.totalQuota = null
        val unlimited = b.quota()
        assertEquals(Long.MAX_VALUE, unlimited.totalBytes)
        assertEquals(319L, unlimited.usedBytes)

        b.delete("w/blobs/ab.bin")
        assertNull(b.readSmall("w/blobs/ab.bin"))
        b.delete("w/blobs/ab.bin") // deleting an absent file is not an error
        assertEquals(
            listOf("w/blobs/cd.bin", "w/extra.txt", "w/manifest.json"),
            b.list("w/").map { it.path },
        )

        // Same-name duplicates are deleted together.
        server.insertOlderFile("blobs", "cd.bin", "dup".toByteArray())
        assertEquals(2, server.fileCountNamed("cd.bin"))
        b.delete("w/blobs/cd.bin")
        assertNull(b.readSmall("w/blobs/cd.bin"))
        assertEquals(0, server.fileCountNamed("cd.bin"))
        assertEquals(listOf("w/extra.txt", "w/manifest.json"), b.list("w/").map { it.path })
    }

    // ---------------------------------------------------------------- root folder

    @Test
    fun rootFolderIsCreatedOnceAndReused() {
        val first = backend(rootFolderId = "")
        val root = first.rootId()
        assertTrue(root.isNotEmpty())
        assertEquals(1, server.folderCountNamed(DriveBackend.ROOT_NAME))
        val requestsAfterCreate = server.requests.size

        assertEquals(root, first.rootId())
        assertEquals(requestsAfterCreate, server.requests.size)

        val second = backend(rootFolderId = "")
        assertEquals(root, second.rootId())
        assertEquals(1, server.folderCountNamed(DriveBackend.ROOT_NAME))

        val ok = second.writeIfMatch("w1/hello.txt", "hi".toByteArray(), null)
        assertTrue(ok is CasResult.Ok, "write: $ok")
        assertContentEquals("hi".toByteArray(), second.readSmall("w1/hello.txt")!!.bytes)
    }

    // ---------------------------------------------------------------- retries / tokens / clock

    @Test
    fun unauthorizedIsRefreshedOnceAndRequestRetried() {
        server.rejectOnceToken = "at-1"
        val b = backend(tokenSource = newTokenSource())

        val ok = b.writeIfMatch("w1/lease.json", "data".toByteArray(), null)
        assertTrue(ok is CasResult.Ok, "write: $ok")
        assertEquals(2, broker.requestCount("/drive/refresh"))
        assertContentEquals("data".toByteArray(), server.storedBytes("lease.json"))

        // The refreshed token is cached: no further refreshes.
        assertNotNull(b.readSmall("w1/lease.json"))
        assertEquals(2, broker.requestCount("/drive/refresh"))
    }

    @Test
    fun rateLimitedAndServerErrorsRetryWithBackoff() {
        val b = backend()
        b.writeIfMatch("w1/lease.json", "hello".toByteArray(), null)
        sleepCalls.clear()

        server.failNextRequests(429, 2)
        val v = b.readSmall("w1/lease.json")
        assertNotNull(v)
        assertContentEquals("hello".toByteArray(), v.bytes)
        assertEquals(listOf(500L, 1_000L), sleepCalls)

        sleepCalls.clear()
        server.failNextRequests(503, 1)
        assertNotNull(b.readSmall("w1/lease.json"))
        assertEquals(listOf(500L), sleepCalls)

        sleepCalls.clear()
        server.failNextRequests(500, 5)
        assertFailsWith<IOException> { b.readSmall("w1/lease.json") }
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L), sleepCalls)
    }

    @Test
    fun brokerFailurePropagatesAsDriveAuthException() {
        broker.handler = { FakeResponse(400, """{"error":"invalid_grant"}""") }
        val b = backend(tokenSource = newTokenSource())
        val e = assertFailsWith<DriveAuthException> { b.readSmall("w1/anything.json") }
        assertEquals(DriveFailure.SIGN_IN_AGAIN, e.failure)
    }

    @Test
    fun serverTimeTracksDateHeaderSkew() {
        // com.sun.net.httpserver always answers with the current time in Date, so a tiny raw
        // socket server answers with a canned RFC 1123 Date to exercise the skew calculation.
        val fixedMillis = 1_700_000_000_000L
        val fixedDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(fixedMillis), ZoneOffset.UTC),
        )
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { socket ->
            val worker = Thread {
                try {
                    socket.accept().use { client ->
                        val input = client.getInputStream()
                        val headerText = StringBuilder()
                        while (!headerText.endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            if (byte < 0) break
                            headerText.append(byte.toChar())
                        }
                        val body = """{"files":[]}""".toByteArray(StandardCharsets.UTF_8)
                        val response = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Date: $fixedDate\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = client.getOutputStream()
                        out.write(response.toByteArray(StandardCharsets.US_ASCII))
                        out.write(body)
                        out.flush()
                    }
                } catch (_: Exception) {
                    // Connection closed during teardown; ignore.
                }
            }
            worker.isDaemon = true
            worker.start()

            val rawBase = "http://127.0.0.1:${socket.localPort}"
            val b = backend(
                apiBase = "$rawBase/drive/v3",
                uploadBase = "$rawBase/upload/drive/v3",
            )
            assertNull(b.readSmall("missing.bin"))
            val estimate = b.serverTimeMillis()
            assertTrue(
                abs(estimate - fixedMillis) < 10_000L,
                "serverTime=$estimate expected ~$fixedMillis",
            )
            worker.join(5_000)
        }
    }
}
