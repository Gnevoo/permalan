// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoxedDriveBackendTest {

    @field:TempDir
    lateinit var tmp: Path

    private fun backend(
        files: InMemoryBoxFiles,
        index: BoxIndex,
        creator: Boolean = true,
        clock: () -> Long = System::currentTimeMillis,
        sleeper: (Long) -> Unit = {},
    ) = BoxedDriveBackend(files, index, isCreator = creator, sleeper = sleeper, clock = clock)

    private fun dirFiles(files: InMemoryBoxFiles, index: BoxIndex): JsonObject {
        val bytes = files.read(index.dir)?.first ?: error("dir file missing")
        return JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject.getAsJsonObject("files")
    }

    private fun storedQuota(files: InMemoryBoxFiles, index: BoxIndex): Quota {
        val bytes = files.read(index.dir)?.first ?: error("dir file missing")
        val root = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
        val q = root.getAsJsonObject("quota") ?: error("dir JSON has no quota: ${String(bytes, Charsets.UTF_8)}")
        return Quota(q["total"].asLong, q["used"].asLong)
    }

    @Test
    fun createThenSecondCreateConflictsWithCurrentEtag() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val b = backend(files, index)
        val bytes = "hello".toByteArray()
        assertNull(b.readSmall("world/lease.json"))

        val first = b.writeIfMatch("world/lease.json", bytes, null)
        assertIs<CasResult.Ok>(first)
        val etag = first.etag
        val box = etag.substringBefore(':')
        val version = etag.substringAfter(':', "")
        assertTrue(box in index.boxes, "etag box should be a pool box: $etag")
        assertTrue(version.isNotEmpty(), "etag should carry a token: $etag")
        assertEquals(version, files.meta(box)?.token)

        val read = b.readSmall("world/lease.json")!!
        assertContentEquals(bytes, read.bytes)
        assertEquals(etag, read.etag)

        val second = b.writeIfMatch("world/lease.json", "other".toByteArray(), null)
        assertIs<CasResult.Conflict>(second)
        assertEquals(etag, second.currentEtag)
        assertContentEquals(bytes, b.readSmall("world/lease.json")!!.bytes)
    }

    @Test
    fun casUpdateAcceptsCurrentEtagAndRejectsStaleEtag() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val b = backend(files, index)
        val v1 = "v1".toByteArray()
        val v2 = "v2".toByteArray()
        val etag1 = (b.writeIfMatch("a.json", v1, null) as CasResult.Ok).etag

        val ok = b.writeIfMatch("a.json", v2, etag1)
        assertIs<CasResult.Ok>(ok)
        val etag2 = ok.etag
        assertNotEquals(etag1, etag2)
        assertEquals(etag1.substringBefore(':'), etag2.substringBefore(':'))
        assertEquals(etag2, b.readSmall("a.json")!!.etag)
        assertContentEquals(v2, b.readSmall("a.json")!!.bytes)

        val stale = b.writeIfMatch("a.json", "v3".toByteArray(), etag1)
        assertIs<CasResult.Conflict>(stale)
        assertEquals(etag2, stale.currentEtag)
        assertContentEquals(v2, b.readSmall("a.json")!!.bytes)
    }

    @Test
    fun uploadDownloadRangeAndOverwrite() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val b = backend(files, index)
        val path = "worlds/x/packs/big.bin"

        val src = tmp.resolve("upload-src.bin")
        val payload = ByteArray(3 * 1024 * 1024) { ((it * 13 + 7) and 0xFF).toByte() }
        Files.write(src, payload)
        var progress = -1L
        b.upload(path, src) { progress = it }
        assertEquals(payload.size.toLong(), progress)

        val read = b.readSmall(path)!!
        assertContentEquals(payload, read.bytes)
        val box = read.etag.substringBefore(':')
        assertTrue(box in index.boxes, "etag box should be a pool box: ${read.etag}")
        assertTrue(read.etag.substringAfter(':').isNotEmpty())

        val target = tmp.resolve("download-dst.bin")
        b.download(path, target)
        assertContentEquals(payload, Files.readAllBytes(target))

        assertContentEquals(payload.copyOfRange(100, 150), b.readRange(path, 100, 50))

        // upload again with different content: overwrites the same box
        val src2 = tmp.resolve("upload-src2.bin")
        val payload2 = ByteArray(1_000_000) { ((it * 3 + 1) and 0xFF).toByte() }
        Files.write(src2, payload2)
        b.upload(path, src2)

        val read2 = b.readSmall(path)!!
        assertContentEquals(payload2, read2.bytes)
        assertEquals(box, read2.etag.substringBefore(':'))
        assertNotEquals(read.etag, read2.etag)
        b.download(path, target)
        assertContentEquals(payload2, Files.readAllBytes(target))
        assertContentEquals(payload2.copyOfRange(100, 150), b.readRange(path, 100, 50))
        assertEquals(payload2.size.toLong(), b.list("worlds/x/packs").single().size)
    }

    @Test
    fun listReturnsOnlyVisibleEntriesUnderPrefix() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        var now = 1_000_000L
        val b = backend(files, index, clock = { now })
        b.writeIfMatch("worlds/x/packs/a.bin", ByteArray(10) { 1 }, null)
        b.writeIfMatch("worlds/x/packs/sub/b.bin", ByteArray(20) { 2 }, null)
        b.writeIfMatch("worlds/x/packs2/c.bin", ByteArray(30) { 3 }, null)
        b.writeIfMatch("worlds/x/other/d.bin", ByteArray(40) { 4 }, null)

        // Simulate a writer that died mid-allocation: a reserved entry (size -1, at = now) written directly.
        val (dirBytes, dirVersion) = files.read(index.dir)!!
        val root = JsonParser.parseString(String(dirBytes, Charsets.UTF_8)).asJsonObject
        val allEntries = root.getAsJsonObject("files")
        val usedBoxes = allEntries.entrySet().map { it.value.asJsonObject["box"].asString }.toSet()
        val reservedBox = index.boxes.first { it !in usedBoxes }
        val reserved = JsonObject().apply {
            addProperty("box", reservedBox)
            addProperty("size", -1)
            addProperty("at", now)
        }
        allEntries.add("worlds/x/packs/reserved.bin", reserved)
        assertIs<BoxCas.Ok>(files.casById(index.dir, root.toString().toByteArray(Charsets.UTF_8), dirVersion))

        val fresh = backend(files, index, clock = { now })
        val listed = fresh.list("worlds/x/packs")
        assertEquals(
            listOf("worlds/x/packs/a.bin", "worlds/x/packs/sub/b.bin"),
            listed.map { it.path }.sorted(),
        )
        assertEquals(
            mapOf("worlds/x/packs/a.bin" to 10L, "worlds/x/packs/sub/b.bin" to 20L),
            listed.associate { it.path to it.size },
        )
        assertNull(fresh.readSmall("worlds/x/packs/reserved.bin"))
        assertEquals(4, fresh.list("").size)
    }

    @Test
    fun deleteFreesBoxAndMissingDeleteIsNoOp() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val b = backend(files, index)
        assertEquals(index.boxes.size, b.freeBoxes())

        val ok = b.writeIfMatch("worlds/x/data.bin", "payload".toByteArray(), null)
        assertIs<CasResult.Ok>(ok)
        val box = ok.etag.substringBefore(':')
        assertEquals(index.boxes.size - 1, b.freeBoxes())

        b.delete("worlds/x/data.bin")
        assertNull(b.readSmall("worlds/x/data.bin"))
        assertEquals(index.boxes.size, b.freeBoxes())
        assertContentEquals(ByteArray(0), files.read(box)!!.first)

        // deleting a missing path is a no-op
        b.delete("worlds/x/does-not-exist.bin")
        assertEquals(index.boxes.size, b.freeBoxes())
        assertNull(b.readSmall("worlds/x/does-not-exist.bin"))
        assertTrue(b.list("worlds/x").isEmpty())
    }

    @Test
    fun poolExhaustionThrowsFull() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld(pool = 3)
        val b = backend(files, index)
        for (i in 0 until 3) {
            assertIs<CasResult.Ok>(b.writeIfMatch("f$i.txt", byteArrayOf(i.toByte()), null))
        }
        assertEquals(0, b.freeBoxes())

        val ex = assertFailsWith<IOException> { b.writeIfMatch("f3.txt", byteArrayOf(3), null) }
        assertTrue(ex.message.orEmpty().contains("full"), "message should mention full: ${ex.message}")
        assertNull(b.readSmall("f3.txt"))
    }

    @Test
    fun staleReservationDoesNotBlockPathAndItsBoxCountsAsFree() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld(pool = 2)
        var now = 5_000_000L
        val reservedBox = index.boxes[0]
        val dirJson = """{"v":1,"files":{"stale.bin":{"box":"$reservedBox","size":-1,"at":$now}}}"""
        files.overwrite(index.dir, dirJson.toByteArray(Charsets.UTF_8))

        val before = backend(files, index, clock = { now })
        assertEquals(1, before.freeBoxes(), "a fresh reservation keeps its box busy")
        assertNull(before.readSmall("stale.bin"))

        now += 10 * 60_000L + 1 // older than the 10 minute stale-reservation window
        val after = backend(files, index, clock = { now })
        assertEquals(2, after.freeBoxes(), "a stale reservation's box counts as free")
        assertNull(after.readSmall("stale.bin"))

        val created = after.writeIfMatch("stale.bin", "fresh".toByteArray(), null)
        assertIs<CasResult.Ok>(created)
        assertContentEquals("fresh".toByteArray(), after.readSmall("stale.bin")!!.bytes)
        assertEquals(1, after.freeBoxes())
    }

    @Test
    fun concurrentCreatesFromTwoPlayersAllExistWithDistinctBoxes() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        // A real (scaled-down) backoff: with a no-op sleeper two tight retry loops can keep colliding
        // until the retry limit, which the randomized delay prevents in real use.
        val backoff: (Long) -> Unit = { ms -> Thread.sleep((ms / 10).coerceAtLeast(1)) }
        val a = backend(files, index, creator = true, sleeper = backoff)
        val b = backend(files, index, creator = false, sleeper = backoff)
        val perPlayer = 20
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        try {
            val futures = listOf(
                pool.submit<Unit> {
                    ready.countDown()
                    start.await()
                    for (i in 0 until perPlayer) {
                        val r = a.writeIfMatch("p1/f$i.bin", "p1-$i".toByteArray(), null)
                        assertIs<CasResult.Ok>(r, "player 1 create $i: $r")
                    }
                },
                pool.submit<Unit> {
                    ready.countDown()
                    start.await()
                    for (i in 0 until perPlayer) {
                        val r = b.writeIfMatch("p2/f$i.bin", "p2-$i".toByteArray(), null)
                        assertIs<CasResult.Ok>(r, "player 2 create $i: $r")
                    }
                },
            )
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        val entries = dirFiles(files, index)
        val expected = (0 until perPlayer).flatMap { listOf("p1/f$it.bin", "p2/f$it.bin") }.toSet()
        assertEquals(expected, entries.entrySet().map { it.key }.toSet())
        val boxes = entries.entrySet().map { it.value.asJsonObject["box"].asString }
        assertEquals(expected.size, boxes.toSet().size, "every path must own a distinct box")
        for (i in 0 until perPlayer) {
            assertContentEquals("p1-$i".toByteArray(), a.readSmall("p1/f$i.bin")!!.bytes)
            assertContentEquals("p2-$i".toByteArray(), b.readSmall("p2/f$i.bin")!!.bytes)
        }
    }

    @Test
    fun concurrentCreateOnSamePathHasExactlyOneWinner() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val b = backend(files, index)
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { i ->
                pool.submit<CasResult> {
                    ready.countDown()
                    start.await()
                    b.writeIfMatch("w/lease.json", "writer-$i".toByteArray(), null)
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val results = futures.map { it.get(30, TimeUnit.SECONDS) }

            val wins = results.filterIsInstance<CasResult.Ok>()
            val conflicts = results.filterIsInstance<CasResult.Conflict>()
            assertEquals(1, wins.size, "results: $results")
            assertEquals(threads - 1, conflicts.size, "results: $results")

            val winner = results.indexOf(wins.single())
            val read = b.readSmall("w/lease.json")!!
            assertContentEquals("writer-$winner".toByteArray(), read.bytes)
            assertEquals(wins.single().etag, read.etag)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun leaseManagerSmokeOnBoxedBackend() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        var now = 1_000_000L
        val b = backend(files, index, creator = true, clock = { now })
        val holder = Holder("id-a", "Alice")
        val lease = LeaseManager(b, "world/lease.json", holder, 10_000L, { now })
        val transports = listOf(Transport("upnp", "10.0.0.1:5000"))

        val acquired = lease.tryAcquire(transports, "mods-hash", "1.21.1")
        assertIs<AcquireResult.Acquired>(acquired)
        assertIs<LeaseStatus.Alive>(lease.status())

        now += 1_000L
        assertTrue(lease.heartbeat())
        assertIs<LeaseStatus.Alive>(lease.status())

        now += 1_000L
        assertTrue(lease.release())
        assertNull(lease.currentLease)
        assertIs<LeaseStatus.Idle>(lease.status())
    }

    @Test
    fun quotaCreatorIsLiveAndFriendReadsStoredDirQuota() {
        val files = InMemoryBoxFiles()
        val index = files.newWorld()
        val creator = backend(files, index, creator = true)
        assertIs<CasResult.Ok>(creator.writeIfMatch("worlds/x/a.bin", "hello".toByteArray(), null))

        val live = creator.quota()
        assertEquals(files.quota(), live)
        assertEquals(1000L, live.totalBytes)
        assertTrue(live.usedBytes > 0)

        val stored = storedQuota(files, index)
        assertEquals(1000L, stored.totalBytes)
        val friend = backend(files, index, creator = false)
        assertEquals(stored, friend.quota())
    }
}
