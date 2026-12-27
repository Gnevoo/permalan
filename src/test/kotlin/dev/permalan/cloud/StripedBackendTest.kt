// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class StripedBackendTest {

    @TempDir
    lateinit var dir: Path

    private val cloudId = "w1"
    private val packsPrefix = "worlds/$cloudId/packs/"

    private val mainTotal = 100L shl 20          // 100 MiB: free after margin ~36 MiB
    private val volumeTotal = 1L shl 30          // 1 GiB: free after margin ~1003 MiB

    private val main by lazy { LocalFolderBackend(dir.resolve("main"), totalBytes = mainTotal) }
    private val volume by lazy { LocalFolderBackend(dir.resolve("v1"), totalBytes = volumeTotal) }

    private fun volumesFilePath(): Path = dir.resolve("main").resolve(WorldVolumes.path(cloudId))

    private fun writeVolumesJson() {
        val volumes = WorldVolumes(
            volumes = listOf(VolumeSpec("v1", "dropbox", "k", "t", "Dropbox")),
        )
        val result = main.writeIfMatch(WorldVolumes.path(cloudId), WorldVolumes.encode(volumes), null)
        check(result is CasResult.Ok) { "could not write volumes.json: $result" }
    }

    private fun striped(): StripedBackend = StripedBackend(
        initialMain = main,
        cloudId = cloudId,
        openVolume = { spec -> if (spec.id == "v1") volume else error("unknown volume ${spec.id}") },
    )

    private fun tempFile(name: String, bytes: ByteArray): Path {
        val f = Files.createTempFile(dir, "upload-", "-$name")
        Files.write(f, bytes)
        return f
    }

    private fun mainFile(rel: String): Path = dir.resolve("main").resolve(rel)
    private fun volumeFile(rel: String): Path = dir.resolve("v1").resolve(rel)

    @Test
    fun `without volumes json pack upload goes to main`() {
        val backend = striped()
        assertFalse(backend.hasVolumes())

        val name = "pack-a.zip"
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        backend.upload(packsPrefix + name, tempFile(name, bytes)) {}

        assertTrue(Files.isRegularFile(mainFile(packsPrefix + name)))
        assertFalse(Files.exists(volumeFile(packsPrefix + name)))
        assertArrayEquals(bytes, backend.readRange(packsPrefix + name, 0, bytes.size))
    }

    @Test
    fun `pack upload goes to the volume with more free space and reads back`() {
        writeVolumesJson()
        val backend = striped()
        assertTrue(backend.hasVolumes())

        val name = "pack-b.zip"
        val bytes = ByteArray(8192) { (it % 199).toByte() }
        backend.upload(packsPrefix + name, tempFile(name, bytes)) {}

        assertTrue(Files.isRegularFile(volumeFile(packsPrefix + name)))
        assertFalse(Files.exists(mainFile(packsPrefix + name)))

        assertArrayEquals(bytes, backend.readRange(packsPrefix + name, 0, bytes.size))
        assertEquals(bytes.size, backend.readRange(packsPrefix + name, 0, 1_000_000).size)

        val downloaded = Files.createTempFile(dir, "download-", ".bin")
        backend.download(packsPrefix + name, downloaded)
        assertArrayEquals(bytes, Files.readAllBytes(downloaded))
    }

    @Test
    fun `non-pack paths always go to main even with volumes`() {
        writeVolumesJson()
        val backend = striped()

        val headBytes = """{"head":1}""".toByteArray()
        val headPath = "worlds/$cloudId/head.json"
        assertTrue(backend.writeIfMatch(headPath, headBytes, null) is CasResult.Ok)
        assertTrue(Files.isRegularFile(mainFile(headPath)))
        assertFalse(Files.exists(volumeFile(headPath)))

        val settingsBytes = """{"settings":1}""".toByteArray()
        val settingsPath = "worlds/$cloudId/settings.json"
        assertTrue(main.writeIfMatch(settingsPath, settingsBytes, null) is CasResult.Ok)
        assertEquals(Versioned(settingsBytes, backend.readSmall(settingsPath)!!.etag), backend.readSmall(settingsPath))
        assertFalse(Files.exists(volumeFile(settingsPath)))
    }

    @Test
    fun `list of packs merges main and volume without duplicates`() {
        writeVolumesJson()
        val backend = striped()

        val mainPack = packsPrefix + "pack-main.zip"
        val volPack = packsPrefix + "pack-vol.zip"
        val mainPath = tempFile("main", ByteArray(1024) { 1 })
        val volPath = tempFile("vol", ByteArray(1024) { 2 })
        main.upload(mainPack, mainPath)
        volume.upload(volPack, volPath)

        val files = backend.list(packsPrefix)
        val paths = files.map { it.path }
        assertEquals(setOf(mainPack, volPack), paths.toSet())
        assertEquals(2, paths.size)
    }

    @Test
    fun `pack placed directly in volume is readable through striped`() {
        writeVolumesJson()
        val backend = striped()

        val name = "pack-direct.zip"
        val path = packsPrefix + name
        val bytes = ByteArray(3000) { (it % 97).toByte() }
        // Bypass striped: write straight into the volume backend.
        volume.upload(path, tempFile(name, bytes))

        assertArrayEquals(bytes, backend.readRange(path, 0, bytes.size))
    }

    @Test
    fun `delete of a pack removes it from the cloud that holds it`() {
        writeVolumesJson()
        val backend = striped()

        val name = "pack-del.zip"
        val path = packsPrefix + name
        backend.upload(path, tempFile(name, ByteArray(2048) { 3 })) {}

        assertTrue(Files.isRegularFile(volumeFile(path)))
        backend.delete(path)
        assertFalse(Files.exists(volumeFile(path)))
        assertFalse(Files.exists(mainFile(path)))
    }

    @Test
    fun `quota returns the sum of main and volume totals`() {
        writeVolumesJson()
        val backend = striped()
        val quota = backend.quota()
        assertEquals(mainTotal + volumeTotal, quota.totalBytes)
        assertEquals(Files.size(volumesFilePath()), quota.usedBytes)
    }

    @Test
    fun `a fresh instance over the same folders finds packs uploaded earlier`() {
        writeVolumesJson()
        val first = striped()
        val name = "pack-persist.zip"
        val path = packsPrefix + name
        val bytes = ByteArray(4096) { (it % 101).toByte() }
        first.upload(path, tempFile(name, bytes)) {}

        val second = localStriped()
        // Re-open the same folders in fresh backend objects.
        assertArrayEquals(bytes, second.readRange(path, 0, bytes.size))
        assertEquals(listOf(path), second.list(packsPrefix).map { it.path })
    }

    @Test
    fun `addVolume writes volumes json and new packs can go to the new cloud`() {
        val backend = striped()
        assertFalse(Files.exists(volumesFilePath()))

        backend.addVolume(VolumeSpec("v1", "dropbox", "k", "t", "Dropbox"))

        val saved = WorldVolumes.parse(main.readSmall(WorldVolumes.path(cloudId))!!.bytes)
        assertEquals(listOf("v1"), saved.volumes.map { it.id })
        assertTrue(backend.hasVolumes())

        val usage = backend.usage()
        assertEquals(2, usage.size)
        assertEquals(StripedBackend.MAIN_ID, usage[0].id)
        assertTrue(usage[0].isMain)
        assertEquals("v1", usage[1].id)
        assertFalse(usage[1].isMain)
        assertEquals("Dropbox", usage[1].label)
        assertEquals(volumeTotal, usage[1].quota!!.totalBytes)

        val name = "pack-new.zip"
        val bytes = ByteArray(2048) { (it % 89).toByte() }
        backend.upload(packsPrefix + name, tempFile(name, bytes)) {}

        assertTrue(Files.isRegularFile(volumeFile(packsPrefix + name)))
        assertFalse(Files.exists(mainFile(packsPrefix + name)))
        assertArrayEquals(bytes, backend.readRange(packsPrefix + name, 0, bytes.size))
    }

    @Test
    fun `addVolume with an existing id throws IllegalArgumentException`() {
        val backend = striped()
        val spec = VolumeSpec("v1", "dropbox", "k", "t", "Dropbox")
        backend.addVolume(spec)

        assertThrows<IllegalArgumentException> { backend.addVolume(spec) }

        val saved = WorldVolumes.parse(main.readSmall(WorldVolumes.path(cloudId))!!.bytes)
        assertEquals(listOf("v1"), saved.volumes.map { it.id })
    }

    @Test
    fun `removeVolume moves every pack to the other clouds and keeps them readable`() {
        writeVolumesJson()
        val bigMain = LocalFolderBackend(dir.resolve("main"), totalBytes = 1L shl 30)
        val bigVolume = LocalFolderBackend(dir.resolve("v1"), totalBytes = 4L shl 30)
        val backend = StripedBackend(
            initialMain = bigMain,
            cloudId = cloudId,
            openVolume = { spec -> if (spec.id == "v1") bigVolume else error("unknown volume ${spec.id}") },
        )

        val packs = (1..3).map { i ->
            val name = "pack-$i.zip"
            val bytes = ByteArray(4096 * i) { ((it + i) % 251).toByte() }
            val path = packsPrefix + name
            backend.upload(path, tempFile(name, bytes)) {}
            path to bytes
        }
        for ((path, _) in packs) {
            assertTrue(Files.isRegularFile(volumeFile(path)), "expected $path in v1")
        }

        val calls = ArrayList<Pair<Int, Int>>()
        backend.removeVolume("v1") { done, total -> calls.add(done to total) }

        for ((path, bytes) in packs) {
            assertFalse(Files.exists(volumeFile(path)), "pack still in v1: $path")
            assertTrue(Files.isRegularFile(mainFile(path)), "pack not in main: $path")
            assertArrayEquals(bytes, Files.readAllBytes(mainFile(path)))
            assertArrayEquals(bytes, backend.readRange(path, 0, bytes.size))
        }
        val saved = WorldVolumes.parse(bigMain.readSmall(WorldVolumes.path(cloudId))!!.bytes)
        assertTrue(saved.volumes.isEmpty())
        assertFalse(backend.hasVolumes())
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3), calls)
        assertEquals(0 to 3, calls.first())
        assertEquals(3 to 3, calls.last())
    }

    @Test
    fun `a draining volume receives no new packs`() {
        val volumes = WorldVolumes(
            volumes = listOf(VolumeSpec("v1", "dropbox", "k", "t", "Dropbox", draining = true)),
        )
        val result = main.writeIfMatch(WorldVolumes.path(cloudId), WorldVolumes.encode(volumes), null)
        check(result is CasResult.Ok) { "could not write volumes.json: $result" }
        val backend = striped()
        backend.reload()

        val name = "pack-drain.zip"
        val path = packsPrefix + name
        val bytes = ByteArray(4096) { (it % 131).toByte() }
        backend.upload(path, tempFile(name, bytes)) {}

        assertTrue(Files.isRegularFile(mainFile(path)))
        assertFalse(Files.exists(volumeFile(path)))
        assertArrayEquals(bytes, backend.readRange(path, 0, bytes.size))
    }

    @Test
    fun `removeVolume of an unknown id throws IllegalArgumentException`() {
        writeVolumesJson()
        val backend = striped()

        assertThrows<IllegalArgumentException> { backend.removeVolume("unknown") }

        val saved = WorldVolumes.parse(main.readSmall(WorldVolumes.path(cloudId))!!.bytes)
        assertEquals(listOf("v1"), saved.volumes.map { it.id })
    }

    private fun localStriped(): StripedBackend {
        val freshMain = LocalFolderBackend(dir.resolve("main"), totalBytes = mainTotal)
        val freshVolume = LocalFolderBackend(dir.resolve("v1"), totalBytes = volumeTotal)
        return StripedBackend(
            initialMain = freshMain,
            cloudId = cloudId,
            openVolume = { spec -> if (spec.id == "v1") freshVolume else error("unknown volume ${spec.id}") },
        )
    }
}
