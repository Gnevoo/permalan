// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import org.junit.jupiter.api.io.TempDir

class WorldFilesTest {
    @field:TempDir
    lateinit var root: Path

    private fun write(path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    @Test
    fun `changes of some folders leave the others for the next complete look`() {
        write("level.dat", "a")
        write("data/raids.dat", "a")
        write("DIM-1/data/raids.dat", "a")
        val files = WorldFiles(root) { emptySet() }
        files.baseline()
        write("level.dat", "changed")
        write("data/raids.dat", "changed")
        Files.delete(root.resolve("DIM-1/data/raids.dat"))
        write("data/new/map.dat", "x")

        val some = files.changes(listOf("data", "DIM-1/data"))
        assertEquals(setOf("data/raids.dat", "data/new/map.dat", "DIM-1/data/raids.dat"), some.keys)
        assertNull(some["DIM-1/data/raids.dat"])
        assertEquals(setOf("level.dat"), files.changes().keys)
        assertTrue(files.changes().isEmpty())
    }

    @Test
    fun `between two saves only what is finished goes`() {
        write("ledger.db", "SQLite format 3\u0000 a")
        write("ledger.db-wal", "a")
        write("mod/state.bin", "a")
        write("mod/moved.txt", "a")
        write("data/DistantHorizons.sqlite", "a")
        val files = WorldFiles(root) { emptySet() }
        files.baseline()
        fun age(path: String, millis: Long) =
            Files.setLastModifiedTime(root.resolve(path), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - millis))

        write("ledger.db", "SQLite format 3\u0000 changed").also { age("ledger.db", 60_000) }
        write("ledger.db-wal", "changed").also { age("ledger.db-wal", 60_000) }
        write("mod/state.bin", "half").also { age("mod/state.bin", -60_000) }
        write("data/DistantHorizons.sqlite", "changed")
        Files.delete(root.resolve("mod/moved.txt"))
        assertEquals(emptySet(), files.changes(anytime = true).keys)

        write("mod/state.bin", "whole").also { age("mod/state.bin", 60_000) }
        write("mod/moved.txt", "new").also { age("mod/moved.txt", 60_000) }
        assertEquals(setOf("mod/state.bin", "mod/moved.txt"), files.changes(anytime = true).keys)

        Files.delete(root.resolve("mod/moved.txt"))
        assertTrue(files.changes(anytime = true).isEmpty())
        val second = files.changes(anytime = true)
        assertEquals(setOf("mod/moved.txt"), second.keys)
        assertNull(second["mod/moved.txt"])
        assertEquals(setOf("ledger.db", "ledger.db-wal"), files.changes().keys)
    }

    @Test
    fun `a file that is written twice in the same moment is sent twice`() {
        // Of a disk that only knows whole seconds, so that a slow computer does not spoil the test.
        val time = java.nio.file.attribute.FileTime.fromMillis((System.currentTimeMillis() / 1000 + 1) * 1000)
        fun writeNow(text: String) {
            write("level.dat", text)
            Files.setLastModifiedTime(root.resolve("level.dat"), time)
        }
        val files = WorldFiles(root) { emptySet() }
        writeNow("a")
        files.baseline()
        assertTrue(files.changes().isEmpty())
        for (text in listOf("b", "c")) {
            writeNow(text)
            assertEquals(setOf("level.dat"), files.changes().keys, text)
            assertTrue(files.changes().isEmpty(), text)
        }
    }

    @Test
    fun `half of a file is never sent`() {
        val whole = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(ByteArray(5_000) { i -> (i * 31).toByte() }) } }.toByteArray()
        val map = root.resolve("data/map_1.dat")
        write("data/map_1.dat", "")
        write("stats/a.json", "{\"stats\":{")
        val files = WorldFiles(root) { emptySet() }
        assertTrue(files.changes().isEmpty())
        Files.write(map, whole.copyOf(whole.size / 2))
        assertTrue(files.changes().isEmpty())
        Files.write(map, whole)
        write("stats/a.json", "{\"stats\":{}}\n")
        val sent = files.changes()
        assertEquals(setOf("data/map_1.dat", "stats/a.json"), sent.keys)
        assertEquals(5_001, sent["data/map_1.dat"]!!.size)
        // Cut again, and gone before it was whole: what was sent has to go too.
        Files.write(map, whole.copyOf(40))
        assertTrue(files.changes().isEmpty())
        Files.delete(map)
        assertEquals(mapOf<String, ByteArray?>("data/map_1.dat" to null), files.changes())
        // Nobody is writing this one any more.
        Files.write(map, whole.copyOf(40))
        Files.setLastModifiedTime(map, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 60_000))
        assertEquals(41, files.changes()["data/map_1.dat"]!!.size)
    }

    @Test
    fun `what is written after the last look is found, but not the same again`() {
        val root = java.nio.file.Files.createTempDirectory("late")
        val data = java.nio.file.Files.createDirectories(root.resolve("data"))
        java.nio.file.Files.writeString(data.resolve("claims"), "one")
        java.nio.file.Files.writeString(data.resolve("same"), "same")
        val files = WorldFiles(root) { emptySet() }
        files.changes()
        assertEquals(emptyList(), files.writtenSince())
        java.nio.file.Files.writeString(data.resolve("claims"), "two")
        java.nio.file.Files.writeString(data.resolve("same"), "same")
        java.nio.file.Files.setLastModifiedTime(data.resolve("claims"), java.nio.file.attribute.FileTime.fromMillis(1))
        java.nio.file.Files.setLastModifiedTime(data.resolve("same"), java.nio.file.attribute.FileTime.fromMillis(1))
        java.nio.file.Files.writeString(data.resolve("new"), "new")
        assertEquals(setOf("data/claims", "data/new"), files.writtenSince().toSet())
    }

    @Test
    fun `a missing folder is no change`() {
        write("level.dat", "a")
        val files = WorldFiles(root) { emptySet() }
        files.baseline()
        assertTrue(files.changes(listOf("pokemon")).isEmpty())
        write("pokemon/party/1.dat", "p")
        assertEquals(setOf("pokemon/party/1.dat"), files.changes(listOf("pokemon")).keys)
    }

    @Test
    fun `data that would be compressed on the disk arrives as such`() {
        val target = "playerdata/x.dat"
        WorldFiles.apply(root, target, WorldFiles.plain("nbt".toByteArray()))
        assertContentEquals(WorldFiles.plain("nbt".toByteArray()), WorldFiles.pack(Files.readAllBytes(root.resolve(target))))
    }

    @Test
    fun `the time goes into level dat and nothing else changes there`() {
        val level = CompoundTag()
        val data = CompoundTag()
        data.putLong("Time", 100)
        data.putInt("rainTime", 5)
        data.putString("LevelName", "w")
        level.put("Data", data)
        dev.hopline.compat.writeNbtFile(level, root.resolve("level.dat"))
        val time = CompoundTag()
        time.putLong("Time", 300)
        time.putInt("rainTime", 9)
        time.putLong("DayTime", 7) // this version keeps it somewhere else
        WorldFiles.putTime(root, WorldFiles.plain(ChunkNbt.toBytes(time)))

        data.putLong("Time", 300)
        data.putInt("rainTime", 9)
        assertEquals(level, dev.hopline.compat.readNbtFile(root.resolve("level.dat")))
    }

    @Test
    fun `newer block entities take the place of those in the chunk`() {
        fun entity(x: Int, y: Int, z: Int, value: Int) = CompoundTag().apply {
            putInt("x", x)
            putInt("y", y)
            putInt("z", z)
            putInt("value", value)
        }
        val rest = CompoundTag()
        rest.put("block_entities", ListTag().apply { add(entity(1, 2, 3, 0)); add(entity(-1, 2, 3, 0)) })
        ChunkNbt.putBlockEntities(rest, mapOf("1,2,3" to entity(1, 2, 3, 5), "7,-8,9" to entity(7, -8, 9, 6)))
        val expected = setOf(entity(-1, 2, 3, 0), entity(1, 2, 3, 5), entity(7, -8, 9, 6))
        assertEquals(expected, (rest.get("block_entities") as ListTag).toSet<Any>())

        val empty = CompoundTag()
        ChunkNbt.putBlockEntities(empty, mapOf("1,2,3" to entity(1, 2, 3, 5)))
        assertEquals(1, (empty.get("block_entities") as ListTag).size)
        assertEquals("7,-8,9", ChunkNbt.position(entity(7, -8, 9, 6)))
        assertNull(ChunkNbt.position(empty))
    }

    @Test
    fun `a forgotten blob is not sent to a new successor`() {
        val log = ReplicaLog()
        log.start("head")
        log.blob("chunk", byteArrayOf(1))
        log.blob("e|1,2,3|chunk", byteArrayOf(2))
        log.mark(1)
        log.blob("e|4,5,6|chunk", byteArrayOf(3))
        log.forget("e|1,2,3|chunk")
        assertEquals(listOf("chunk", "e|4,5,6|chunk"), log.since("head")!!.flatMap { it.blobs.keys })
    }

    @Test
    fun `a database and the files next to it always belong together`() {
        fun age(path: String, millis: Long) =
            Files.setLastModifiedTime(root.resolve(path), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - millis))

        write("ledger.db", "SQLite format 3\u0000 a").also { age("ledger.db", 60_000) }
        write("ledger.db-wal", "transactions").also { age("ledger.db-wal", 60_000) }
        val files = WorldFiles(root) { emptySet() }
        files.baseline()

        // All of it is in the database now, and the other file is gone: the next host must not lose it on its own.
        write("ledger.db", "SQLite format 3\u0000 a and transactions")
        Files.delete(root.resolve("ledger.db-wal"))
        repeat(3) { assertTrue(files.changes(anytime = true).isEmpty()) }
        val saved = files.changes()
        assertEquals(setOf("ledger.db", "ledger.db-wal"), saved.keys)
        assertEquals(null, saved["ledger.db-wal"])

        // Emptied a moment ago, at the last save of all: that is not half a file.
        write("ledger.db-wal", "more").also { age("ledger.db-wal", 60_000) }
        files.changes()
        write("ledger.db", "SQLite format 3\u0000 a, transactions and more")
        write("ledger.db-wal", "")
        assertEquals(setOf("ledger.db", "ledger.db-wal"), files.changes().keys)
    }
}
