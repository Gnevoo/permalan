// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class MoveFolderTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a file that is still open only delays the move`() {
        val from = Files.createDirectories(dir.resolve("from"))
        // Windows refuses to move a folder with an open file in it; elsewhere this simply works at once.
        val open = java.io.RandomAccessFile(from.resolve("a.mca").toFile(), "rw")
        val closer = thread { Thread.sleep(400); open.close() }
        AtomicFiles.moveFolder(from, dir.resolve("to"))
        closer.join()
        assertTrue(Files.exists(dir.resolve("to/a.mca")))
    }

    @Test
    fun `a file that somebody reads only delays its replacement`() {
        val target = Files.writeString(dir.resolve("level.dat"), "old")
        val new = Files.writeString(dir.resolve("level.dat.tmp"), "new")
        // As above: java.io does not share the right to delete, like many programs on Windows.
        val open = java.io.FileInputStream(target.toFile())
        val closer = thread { Thread.sleep(400); open.close() }
        AtomicFiles.replace(new, target)
        closer.join()
        assertEquals("new", Files.readString(target))
        assertEquals(false, Files.exists(new))
    }

    @Test
    fun `an existing target fails at once`() {
        val from = Files.createDirectories(dir.resolve("from"))
        Files.createDirectories(dir.resolve("to/full"))
        val t0 = System.nanoTime()
        assertFailsWith<java.nio.file.FileSystemException> { AtomicFiles.moveFolder(from, dir.resolve("to"), 300) }
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 5_000)
    }

    @Test
    fun `a free port is free over TCP and UDP and below what systems hand out`() {
        val port = GamePort.free()
        assertTrue(port < 32_768)
        java.net.DatagramSocket(port).use { assertEquals(false, GamePort.isFree(port)) }
    }
}
