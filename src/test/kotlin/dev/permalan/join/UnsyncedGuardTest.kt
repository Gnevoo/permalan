// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.stream.Collectors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UnsyncedGuardTest {

    @TempDir
    lateinit var tmp: Path

    private fun at(file: Path, ms: Long) {
        Files.setLastModifiedTime(file, FileTime.fromMillis(ms))
    }

    @Test
    fun `world older than state is synced`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world.resolve("region"))
        val region = world.resolve("region/r.0.0.mca")
        Files.write(region, byteArrayOf(1))
        val state = tmp.resolve("state.json")
        Files.write(state, byteArrayOf(2))
        at(region, 10_000L)
        at(state, 20_000L)
        assertFalse(UnsyncedGuard.hasUnsyncedChanges(world, state))
    }

    @Test
    fun `region newer than state by 10s is unsynced`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world.resolve("region"))
        val region = world.resolve("region/r.0.0.mca")
        Files.write(region, byteArrayOf(1))
        val state = tmp.resolve("state.json")
        Files.write(state, byteArrayOf(2))
        at(state, 20_000L)
        at(region, 30_000L)
        assertTrue(UnsyncedGuard.hasUnsyncedChanges(world, state))
    }

    @Test
    fun `only session lock newer is not unsynced`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world)
        val file = world.resolve("level.dat")
        Files.write(file, byteArrayOf(1))
        val lock = world.resolve("session.lock")
        Files.write(lock, byteArrayOf(3))
        val state = tmp.resolve("state.json")
        Files.write(state, byteArrayOf(2))
        at(state, 20_000L)
        at(file, 10_000L)
        at(lock, 99_000L)
        assertFalse(UnsyncedGuard.hasUnsyncedChanges(world, state))
    }

    @Test
    fun `missing state file is not unsynced`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world)
        Files.write(world.resolve("level.dat"), byteArrayOf(1))
        assertFalse(UnsyncedGuard.hasUnsyncedChanges(world, tmp.resolve("missing-state.json")))
    }

    @Test
    fun `backup prunes oldest tagged zips and leaves unrelated zip`() {
        val world = tmp.resolve("world")
        Files.createDirectories(world)
        Files.write(world.resolve("level.dat"), byteArrayOf(1, 2, 3))
        val backups = tmp.resolve("permalan").resolve("backups")
        Files.createDirectories(backups)
        val base = 10_000_000L
        for (i in 1..6) {
            val fake = backups.resolve("MyWorld-sin-subir-2026010${i}-12000${i}.zip")
            Files.write(fake, byteArrayOf(0))
            at(fake, base + i * 1000L)
        }
        val unrelated = backups.resolve("OtherWorld-20260101-120000.zip")
        Files.write(unrelated, byteArrayOf(0))
        at(unrelated, base)

        val produced = UnsyncedGuard.backupUnsynced(tmp, "MyWorld", world, keep = 5)
        assertTrue(Files.isRegularFile(produced))
        assertTrue(produced.fileName.toString().startsWith("MyWorld-sin-subir-"), produced.fileName.toString())
        assertEquals(backups.toAbsolutePath(), produced.toAbsolutePath().parent)

        val matching = Files.list(backups).use { s ->
            s.filter {
                val n = it.fileName.toString()
                n.startsWith("MyWorld-sin-subir-") && n.endsWith(".zip")
            }.collect(Collectors.toList())
        }
        assertEquals(5, matching.size)
        assertTrue(matching.contains(produced))
        // newest fake (i=6) kept, oldest (i=1) removed
        assertTrue(matching.any { it.fileName.toString() == "MyWorld-sin-subir-20260106-120006.zip" })
        assertFalse(matching.any { it.fileName.toString() == "MyWorld-sin-subir-20260101-120001.zip" })
        assertTrue(Files.isRegularFile(unrelated))
    }
}
