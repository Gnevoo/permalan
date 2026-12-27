// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class AtomicFilesTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `write creates parent folders and replaces content`() {
        val target = dir.resolve("a").resolve("b").resolve("file.json")
        AtomicFiles.writeAtomic(target, "first")
        assertEquals("first", Files.readString(target, StandardCharsets.UTF_8))
        AtomicFiles.writeAtomic(target, "second ñ")
        assertEquals("second ñ", Files.readString(target, StandardCharsets.UTF_8))
        val bytes = byteArrayOf(1, 2, 3)
        AtomicFiles.writeAtomic(target, bytes)
        assertArrayEquals(bytes, Files.readAllBytes(target))
        assertFalse(Files.exists(AtomicFiles.tempFor(target)))
        assertEquals("file.json.tmp", AtomicFiles.tempFor(target).fileName.toString())
    }

    @Test
    fun `temp file is removed and target kept when the writer fails`() {
        val target = dir.resolve("state.json")
        AtomicFiles.writeAtomic(target, "old")
        assertThrows(IOException::class.java) {
            AtomicFiles.writeAtomic(target) { tmp ->
                Files.writeString(tmp, "partial")
                throw IOException("boom")
            }
        }
        assertFalse(Files.exists(AtomicFiles.tempFor(target)))
        assertEquals("old", Files.readString(target))
    }

    @Test
    fun `temp file is removed when the move fails`() {
        // A non-empty directory cannot be replaced by a file.
        val target = dir.resolve("busy")
        Files.createDirectories(target.resolve("child"))
        assertThrows(IOException::class.java) { AtomicFiles.writeAtomic(target, "x") }
        assertFalse(Files.exists(AtomicFiles.tempFor(target)))
        assertTrue(Files.isDirectory(target.resolve("child")))
    }

    @Test
    fun `deleteRecursively removes a tree`() {
        val root = dir.resolve("tree")
        Files.createDirectories(root.resolve("x").resolve("y"))
        Files.writeString(root.resolve("x").resolve("y").resolve("f.txt"), "1")
        Files.writeString(root.resolve("g.txt"), "2")
        AtomicFiles.deleteRecursively(root)
        assertFalse(Files.exists(root))
        assertTrue(Files.exists(dir))
    }

    @Test
    fun `deleteRecursively does nothing on a missing path`() {
        AtomicFiles.deleteRecursively(dir.resolve("missing"))
        assertTrue(Files.exists(dir))
    }
}
