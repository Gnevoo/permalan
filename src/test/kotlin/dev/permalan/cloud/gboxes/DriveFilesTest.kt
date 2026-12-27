// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import dev.permalan.cloud.gdrive.DriveBroker
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.cloud.gdrive.FakeDriveBroker
import dev.permalan.cloud.gdrive.FakeDriveServer
import dev.permalan.cloud.gdrive.FakeResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveFilesTest {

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

    private fun files(
        sleeper: (Long) -> Unit = { sleepCalls.add(it) },
        settleMs: Long = 0,
    ): DriveFiles = DriveFiles(
        tokens = newTokenSource(),
        apiBase = server.apiBase,
        uploadBase = server.uploadBase,
        sleeper = sleeper,
        settleMs = settleMs,
    )

    // ---------------------------------------------------------------- create / meta / read

    @Test
    fun createsFolderAndFileThenReadsIt() {
        val f = files()
        val folder = f.createFolder("PermaLAN boxes - world")
        assertTrue(folder.isNotEmpty())
        assertEquals(1, server.folderCountNamed("PermaLAN boxes - world"))

        val payload = "index-content".toByteArray()
        val fileId = f.createFile(folder, "index", payload)
        assertTrue(fileId.isNotEmpty())
        assertEquals(1, server.fileCountNamed("index"))

        val meta = f.meta(fileId)!!
        assertEquals(fileId, meta.id)
        assertEquals(payload.size.toLong(), meta.size)
        assertTrue(meta.version.isNotEmpty())
        assertNull(meta.nonce)

        val read = f.read(fileId)!!
        assertContentEquals(payload, read.first)
        assertEquals(meta.token, read.second)
    }

    @Test
    fun metaReturnsNullOnUnknownId() {
        val f = files()
        assertNull(f.meta("no-such-id"))
        assertNull(f.read("no-such-id"))
    }

    // ---------------------------------------------------------------- overwrite

    @Test
    fun overwriteSmallReplacesContentAndBumpsVersion() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "box-000", "old".toByteArray())
        val before = f.meta(id)!!.token

        val payload = ByteArray(1200) { ((it * 17 + 5) % 249).toByte() }
        val token = f.overwrite(id, payload)

        assertNotEquals(before, token)
        assertEquals(token, f.meta(id)!!.token)
        assertEquals(1, server.fileCountNamed("box-000"))
        val read = f.read(id)!!
        assertEquals(token, read.second)
        assertContentEquals(payload, read.first)
    }

    @Test
    fun overwriteLargeUsesResumableUploadAndReadMatches() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "box-001", "old".toByteArray())
        val size = 13 * 1024 * 1024
        val payload = ByteArray(size) { ((it * 13 + 7) % 251).toByte() }

        val token = f.overwrite(id, payload)

        assertEquals(2, server.requests.count { it.startsWith("PUT /upload-session/") })
        assertEquals(token, f.meta(id)!!.token)
        assertEquals(1, server.fileCountNamed("box-001"))
        val read = f.read(id)!!
        assertEquals(token, read.second)
        assertContentEquals(payload, read.first)

        val eight = 8L * 1024 * 1024
        assertContentEquals(
            payload.copyOfRange((eight - 4).toInt(), (eight + 4).toInt()),
            f.readRange(id, eight - 4, 8),
        )
    }

    @Test
    fun overwriteFileLargeReportsProgressAndSmallUsesMediaPatch() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "box-002", ByteArray(0))
        val size = 10 * 1024 * 1024
        val payload = ByteArray(size) { ((it * 29 + 3) % 251).toByte() }
        val source = tempDir.resolve("pack.bin")
        Files.write(source, payload)

        val progress = mutableListOf<Long>()
        val token = f.overwriteFile(id, source) { progress.add(it) }

        val eight = 8L * 1024 * 1024
        assertEquals(listOf(eight, size.toLong()), progress)
        assertEquals(token, f.meta(id)!!.token)
        assertEquals(size.toLong(), f.meta(id)!!.size)
        assertContentEquals(payload, f.read(id)!!.first)

        val small = tempDir.resolve("small.bin")
        val smallPayload = ByteArray(64) { (it % 251).toByte() }
        Files.write(small, smallPayload)
        val smallProgress = mutableListOf<Long>()
        val second = f.overwriteFile(id, small) { smallProgress.add(it) }

        assertEquals(listOf(64L), smallProgress)
        assertNotEquals(token, second)
        assertEquals(second, f.meta(id)!!.token)
        assertEquals(second, f.read(id)!!.second)
        assertContentEquals(smallPayload, f.read(id)!!.first)
    }

    // ---------------------------------------------------------------- readRange

    @Test
    fun readRangeReturnsRequestedSlices() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "range.bin", "0123456789".toByteArray())

        assertContentEquals("2345".toByteArray(), f.readRange(id, 2, 4))
        assertContentEquals("789".toByteArray(), f.readRange(id, 7, 100))
        assertContentEquals(ByteArray(0), f.readRange(id, 10, 5))
        assertContentEquals(ByteArray(0), f.readRange(id, 0, 0))
    }

    // ---------------------------------------------------------------- CAS

    @Test
    fun casByIdSucceedsWithCurrentVersionAndConflictsWithStale() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "dir.json", "{\"v\":1}".toByteArray())
        val t1 = f.meta(id)!!.token

        val payload = "{\"v\":1,\"files\":{}}".toByteArray()
        val ok = f.casById(id, payload, t1)
        assertTrue(ok is BoxCas.Ok, "cas: $ok")
        val t2 = ok.version
        assertNotEquals(t1, t2)
        assertEquals(t2, f.meta(id)!!.token)
        val read = f.read(id)!!
        assertEquals(t2, read.second)
        assertContentEquals(payload, read.first)

        // every successful CAS tags the file with a fresh 16-hex nonce
        val nonce = f.meta(id)!!.nonce!!
        assertEquals(t2, nonce)
        assertTrue(Regex("[0-9a-f]{16}").matches(nonce), "nonce: $nonce")

        // a stale expected token reports the current token and leaves the content alone
        assertEquals(BoxCas.Conflict(t2), f.casById(id, "stale".toByteArray(), t1))
        assertEquals(t2, f.meta(id)!!.token)
        assertContentEquals(payload, f.read(id)!!.first)

        // unknown id: conflict with no current token
        assertEquals(BoxCas.Conflict(null), f.casById("no-such-id", "x".toByteArray(), t2))
    }

    @Test
    fun casByIdConflictsWhenAnotherWriterChangesNonceDuringSettle() {
        var hook: (() -> Unit)? = null
        val sleeper: (Long) -> Unit = { ms ->
            sleepCalls.add(ms)
            hook?.invoke()
            hook = null
        }
        val f = files(sleeper = sleeper, settleMs = 2_000L)
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "dir.json", "v1".toByteArray())
        val t1 = f.meta(id)!!.token
        sleepCalls.clear()

        var foreignVersion: String? = null
        hook = {
            foreignVersion = server.setAppProperties("dir.json", mapOf("plw" to "foreign-writer"))
        }
        val result = f.casById(id, "v2".toByteArray(), t1)

        assertNotNull(foreignVersion)
        assertEquals(BoxCas.Conflict("foreign-writer"), result)
        assertEquals("foreign-writer", f.meta(id)!!.token)
        assertEquals(listOf(2_000L), sleepCalls)
    }

    @Test
    fun casByIdAcceptsReadTokenAfterVersionOnlyBump() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "dir.json", "{\"v\":1}".toByteArray())

        // an unconditional overwrite stamps a nonce, so read returns that nonce as token
        f.overwrite(id, "{\"v\":2}".toByteArray())
        val (_, token) = f.read(id)!!
        val beforeVersion = f.meta(id)!!.version

        // Drive bumps version asynchronously after a write, without touching appProperties
        val bumpedVersion = server.bumpVersionOnly("dir.json")
        assertNotNull(bumpedVersion)
        assertNotEquals(beforeVersion, bumpedVersion)
        assertEquals(bumpedVersion, f.meta(id)!!.version)
        assertEquals(token, f.read(id)!!.second)

        val payload = "{\"v\":3}".toByteArray()
        val result = f.casById(id, payload, token)
        assertIs<BoxCas.Ok>(result, "cas: $result")
        assertContentEquals(payload, f.read(id)!!.first)
    }

    // ---------------------------------------------------------------- permissions

    @Test
    fun shareListsAndRemovesPermissions() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "index", "{}".toByteArray())

        val permId = f.share(folder, "friend@example.com")
        assertTrue(permId.isNotEmpty())
        f.setAnyoneReader(folder)
        f.setAnyoneReader(id)
        val second = f.share(folder, "other@example.com")

        // only type=user permissions are listed; the anyone:reader ones are not
        assertEquals(
            setOf(permId to "friend@example.com", second to "other@example.com"),
            f.listPermissions(folder).toSet(),
        )
        assertTrue(f.listPermissions(id).isEmpty())

        f.removePermission(folder, permId)
        assertEquals(listOf(second to "other@example.com"), f.listPermissions(folder))
    }

    // ---------------------------------------------------------------- download / quota / trash

    @Test
    fun downloadQuotaTrashAndServerTime() {
        val f = files()
        val folder = f.createFolder("boxes")
        val id = f.createFile(folder, "box-010", "0123456789".toByteArray())

        val target = tempDir.resolve("out.bin")
        f.download(id, target)
        assertContentEquals("0123456789".toByteArray(), Files.readAllBytes(target))
        // overwriting an existing target works and leaves no temp files behind
        Files.write(target, "old".toByteArray())
        f.download(id, target)
        assertContentEquals("0123456789".toByteArray(), Files.readAllBytes(target))
        assertEquals(1L, Files.list(tempDir).use { it.count() })

        server.totalQuota = 10_000L
        val q = f.quota()
        assertEquals(10_000L, q.totalBytes)
        assertEquals(10L, q.usedBytes)
        server.totalQuota = null
        val unlimited = f.quota()
        assertEquals(Long.MAX_VALUE / 2, unlimited.totalBytes)
        assertEquals(10L, unlimited.usedBytes)

        // the fake answers with the current time in Date, so the skew is near zero
        assertTrue(abs(f.serverTimeMillis() - System.currentTimeMillis()) < 60_000L)

        f.trash(id)
        assertNull(f.meta(id))
        assertNull(f.read(id))
        f.trash(id) // trashing an absent file is not an error
    }
}
