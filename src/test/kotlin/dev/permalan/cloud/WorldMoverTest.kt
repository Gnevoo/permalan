// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorldMoverTest {

    @TempDir
    lateinit var dir: Path

    private val cloudId = "w1"
    private val root = "worlds/$cloudId/"
    private val skipped = listOf("lease.json", "moved.json", "p2p/", "handoff/")

    private fun backend(name: String): LocalFolderBackend = LocalFolderBackend(dir.resolve(name))

    private fun tempFile(name: String, bytes: ByteArray): Path {
        val f = Files.createTempFile(dir, "upload-", "-$name")
        Files.write(f, bytes)
        return f
    }

    private fun writeText(backend: StorageBackend, path: String, text: String) {
        val result = backend.writeIfMatch(path, text.toByteArray(), null)
        check(result is CasResult.Ok) { "could not write $path: $result" }
    }

    private fun putMoved(backend: StorageBackend, appKey: String, refreshToken: String, label: String) {
        val moved = MovedTo("dropbox", appKey, refreshToken, label, 1L)
        val result = backend.writeIfMatch(MovedTo.path(cloudId), MovedTo.encode(moved), null)
        check(result is CasResult.Ok) { "could not write moved.json: $result" }
    }

    private fun text(backend: StorageBackend, path: String): String? =
        backend.readSmall(path)?.bytes?.toString(Charsets.UTF_8)

    @Test
    fun `move copies the world and skips lease, p2p and handoff files`() {
        val from = backend("from")
        val to = backend("to")
        val texts = mapOf(
            root + "head.json" to """{"head":1}""",
            root + "settings.json" to """{"settings":1}""",
            root + "manifests/1.json" to """{"manifest":1}""",
            root + "lease.json" to """{"lease":1}""",
            root + "p2p/abc.json" to """{"p2p":1}""",
            root + "handoff/x.json" to """{"handoff":1}""",
        )
        for ((path, content) in texts) writeText(from, path, content)
        val packPath = root + "packs/p1"
        val packBytes = ByteArray(4096) { (it % 251).toByte() }
        from.upload(packPath, tempFile("p1", packBytes))

        val target = MovedTo("s3", "k", "t", "R2", 1L)
        WorldMover.move(from, to, cloudId, target)

        for (path in listOf(root + "head.json", root + "settings.json", root + "manifests/1.json")) {
            assertEquals(texts[path], text(to, path), "missing or changed: $path")
        }
        assertArrayEquals(packBytes, to.readRange(packPath, 0, packBytes.size))
        assertEquals(listOf(packPath), to.list(root + "packs/").map { it.path })

        for (path in listOf("lease.json", "p2p/abc.json", "handoff/x.json", "moved.json")) {
            assertNull(to.readSmall(root + path), "should not be copied: $path")
            assertTrue(to.list(root + path).isEmpty(), "should not be copied: $path")
        }

        assertEquals(target, MovedTo.read(from, cloudId))
        // Nothing was deleted from the source.
        for ((path, content) in texts) {
            assertEquals(content, text(from, path), "source lost or changed: $path")
        }
        assertArrayEquals(packBytes, from.readRange(packPath, 0, packBytes.size))
    }

    @Test
    fun `move is resumable and recopies mutable files`() {
        val from = backend("from")
        val to = backend("to")
        val target = MovedTo("s3", "k", "t", "R2", 1L)
        val headPath = root + "head.json"
        val pack1 = root + "packs/p1"
        val pack2 = root + "packs/p2"
        val pack1Bytes = ByteArray(4096) { (it % 251).toByte() }
        val pack2Bytes = ByteArray(3072) { (it % 199).toByte() }
        writeText(from, headPath, """{"head":1}""")
        writeText(from, root + "settings.json", """{"settings":1}""")
        writeText(from, root + "manifests/1.json", """{"manifest":1}""")
        writeText(from, root + "lease.json", """{"lease":1}""")
        writeText(from, root + "p2p/abc.json", """{"p2p":1}""")
        writeText(from, root + "handoff/x.json", """{"handoff":1}""")
        from.upload(pack1, tempFile("p1", pack1Bytes))

        WorldMover.move(from, to, cloudId, target)

        val current = from.readSmall(headPath)!!
        val newHead = """{"head":2}"""
        assertTrue(from.writeIfMatch(headPath, newHead.toByteArray(), current.etag) is CasResult.Ok)
        from.upload(pack2, tempFile("p2", pack2Bytes))
        from.delete(MovedTo.path(cloudId))
        assertNull(from.readSmall(MovedTo.path(cloudId)))

        val calls = ArrayList<Pair<Int, Int>>()
        WorldMover.move(from, to, cloudId, target) { done, total -> calls.add(done to total) }

        assertEquals(newHead, text(to, headPath))
        assertArrayEquals(pack1Bytes, to.readRange(pack1, 0, pack1Bytes.size))
        assertArrayEquals(pack2Bytes, to.readRange(pack2, 0, pack2Bytes.size))
        assertEquals(target, MovedTo.read(from, cloudId))

        val n = from.list(root).count { f -> skipped.none { f.path.removePrefix(root).startsWith(it) } }
        assertEquals(5, n)
        assertEquals(0 to n, calls.first())
        assertEquals(n to n, calls.last())
        assertEquals(n + 1, calls.size)
    }

    @Test
    fun `MovedTo toString hides credentials`() {
        val text = MovedTo("s3", "APPKEY-secret", "REFRESH-secret", "R2", 1L).toString()
        assertFalse(text.contains("APPKEY-secret"), "toString leaked appKey: $text")
        assertFalse(text.contains("REFRESH-secret"), "toString leaked refreshToken: $text")
        assertTrue(text.contains("s3"))
        assertTrue(text.contains("R2"))
    }

    @Test
    fun `MovedTo parse rejects incomplete json`() {
        assertThrows<IllegalArgumentException> {
            MovedTo.parse("""{"provider":"s3"}""".toByteArray())
        }
    }

    @Test
    fun `StripedBackend follows moved json to the new main cloud`() {
        val a = backend("a")
        val b = backend("b")
        val headPath = root + "head.json"
        writeText(b, headPath, "new")
        writeText(a, headPath, "old")
        val moved = MovedTo("dropbox", "kb", "tb", "B", 1L)
        assertTrue(a.writeIfMatch(MovedTo.path(cloudId), MovedTo.encode(moved), null) is CasResult.Ok)

        val events = ArrayList<MovedTo>()
        val striped = StripedBackend(
            initialMain = a,
            cloudId = cloudId,
            openVolume = { spec -> if (spec.appKey == "kb") b else error("unexpected volume ${spec.appKey}") },
            onMoved = { events.add(it) },
        )

        assertEquals("new", text(striped, headPath))
        assertEquals("new", text(striped, headPath))
        assertEquals(1, events.size)
        assertEquals(moved, events.single())
        assertSame(b, striped.mainBackend())
    }

    @Test
    fun `recheckRedirect follows a move made after the world was first opened`() {
        val a = backend("a")
        val b = backend("b")
        val headPath = root + "head.json"
        writeText(a, headPath, "old")
        writeText(b, headPath, "new")
        val striped = StripedBackend(
            initialMain = a,
            cloudId = cloudId,
            openVolume = { spec -> if (spec.appKey == "kb") b else error("unexpected volume ${spec.appKey}") },
        )
        assertEquals("old", text(striped, headPath))
        assertFalse(striped.recheckRedirect())
        assertFalse(striped.isMovedAway())

        // Another client moves the world while this instance stays cached.
        val moved = MovedTo("dropbox", "kb", "tb", "B", 1L)
        assertTrue(a.writeIfMatch(MovedTo.path(cloudId), MovedTo.encode(moved), null) is CasResult.Ok)
        assertEquals("old", text(striped, headPath))

        assertTrue(striped.recheckRedirect())
        assertEquals("new", text(striped, headPath))
        assertSame(b, striped.mainBackend())
        assertFalse(striped.isMovedAway())
    }

    @Test
    fun `addVolume refuses a cloud that already holds the world`() {
        val a = backend("a")
        val old = backend("old")
        writeText(old, root + "packs/1-0.pack", "x")
        val striped = StripedBackend(
            initialMain = a,
            cloudId = cloudId,
            openVolume = { spec -> if (spec.appKey == "kold") old else error("unexpected volume ${spec.appKey}") },
        )
        assertThrows<CloudHoldsWorldException> {
            striped.addVolume(VolumeSpec("v1", "dropbox", "kold", "t", "Old"))
        }
        assertNull(WorldVolumes.load(a, cloudId))
    }

    @Test
    fun `StripedBackend stops after three hops`() {
        val a = backend("a")
        val b = backend("b")
        val c = backend("c")
        val d = backend("d")
        val e = backend("e")
        val headPath = root + "head.json"
        writeText(d, headPath, "at-d")
        putMoved(a, "kb", "tb", "B")
        putMoved(b, "kc", "tc", "C")
        putMoved(c, "kd", "td", "D")
        putMoved(d, "ke", "te", "E")

        val byKey = mapOf("kb" to b, "kc" to c, "kd" to d, "ke" to e)
        val events = ArrayList<MovedTo>()
        val striped = StripedBackend(
            initialMain = a,
            cloudId = cloudId,
            openVolume = { spec -> byKey[spec.appKey] ?: error("unexpected volume ${spec.appKey}") },
            onMoved = { events.add(it) },
        )

        assertEquals("at-d", text(striped, headPath))
        assertSame(d, striped.mainBackend())
        assertEquals(3, events.size)
        assertEquals(listOf("kb", "kc", "kd"), events.map { it.appKey })
        assertTrue(e.list(root).isEmpty())
    }

    @Test
    fun `redirectTo switches main without reading moved json`() {
        val a = backend("a")
        val b = backend("b")
        putMoved(a, "ke", "te", "E")
        val events = ArrayList<MovedTo>()
        val striped = StripedBackend(
            initialMain = a,
            cloudId = cloudId,
            openVolume = { spec -> error("moved.json should not be followed: ${spec.appKey}") },
            onMoved = { events.add(it) },
        )

        striped.redirectTo(b)

        val settingsPath = root + "settings.json"
        val bytes = """{"settings":"new"}""".toByteArray()
        assertTrue(striped.writeIfMatch(settingsPath, bytes, null) is CasResult.Ok)

        assertNotNull(b.readSmall(settingsPath))
        assertArrayEquals(bytes, b.readSmall(settingsPath)!!.bytes)
        assertNull(a.readSmall(settingsPath))
        assertTrue(events.isEmpty())
    }
}
