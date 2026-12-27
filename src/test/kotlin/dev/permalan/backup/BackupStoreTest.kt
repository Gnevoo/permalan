// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.backup

import dev.hopline.compat.compoundOrEmpty
import dev.hopline.compat.stringOr
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackupStoreTest {

    @field:TempDir
    lateinit var tmp: Path

    private val stampFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val displayFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    private val day = 86_400_000L

    private fun stamp(millis: Long): String =
        stampFmt.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private fun display(millis: Long): String =
        displayFmt.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private fun writeLevelDat(worldDir: Path, levelName: String) {
        Files.createDirectories(worldDir)
        val root = CompoundTag()
        val data = CompoundTag()
        data.putString("LevelName", levelName)
        root.put("Data", data)
        dev.hopline.compat.writeNbtFile(root, worldDir.resolve("level.dat"))
    }

    private fun readLevelName(worldDir: Path): String {
        val root = dev.hopline.compat.readNbtFile(worldDir.resolve("level.dat"))
        return root.compoundOrEmpty("Data").stringOr("LevelName", "")
    }

    private fun levelDatBytes(levelName: String): ByteArray {
        val scratch = Files.createTempDirectory(tmp, "nbt-")
        writeLevelDat(scratch, levelName)
        return Files.readAllBytes(scratch.resolve("level.dat"))
    }

    private fun writeZip(dest: Path, entries: Map<String, ByteArray>) {
        dest.parent?.let { Files.createDirectories(it) }
        ZipOutputStream(Files.newOutputStream(dest)).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    @Test
    fun `list reports kinds, derived world names and ignores non-backups`() {
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { 1_700_000_000_000L }

        val dirBackup = dir.resolve("Mundo_uno-anterior-20250101-120000")
        Files.createDirectories(dirBackup.resolve("region"))
        Files.write(dirBackup.resolve("region/r.0.0.mca"), ByteArray(10) { 1 })
        Files.write(dirBackup.resolve("level.dat"), ByteArray(4))
        Files.setLastModifiedTime(dirBackup, FileTime.fromMillis(1_000L))

        val unsyncedZip = dir.resolve("Mundo_dos-sin-subir-20250202-130000.zip")
        writeZip(unsyncedZip, mapOf("level.dat" to ByteArray(7)))
        Files.setLastModifiedTime(unsyncedZip, FileTime.fromMillis(2_000L))

        val modsZip = dir.resolve("Mi_mundo-20250303-140000.zip")
        writeZip(modsZip, linkedMapOf("level.dat" to ByteArray(5), "region/r.0.0.mca" to ByteArray(3)))
        Files.setLastModifiedTime(modsZip, FileTime.fromMillis(3_000L))

        Files.writeString(dir.resolve("backups.json"), "{}")
        Files.writeString(dir.resolve(".oculto.zip"), "x")
        Files.writeString(dir.resolve("algo.tmp"), "x")
        Files.writeString(dir.resolve("notas.txt"), "x")

        val entries = store.list()
        assertEquals(3, entries.size)

        // newest first
        assertEquals("Mi_mundo-20250303-140000.zip", entries[0].name)
        assertEquals("Mundo_dos-sin-subir-20250202-130000.zip", entries[1].name)
        assertEquals("Mundo_uno-anterior-20250101-120000", entries[2].name)

        assertEquals(BackupKind.MODS, entries[0].kind)
        assertFalse(entries[0].isDirectory)
        assertEquals("Mi mundo", entries[0].worldName)
        assertEquals(3_000L, entries[0].createdAtMillis)
        assertEquals(Files.size(modsZip), entries[0].sizeBytes)
        assertFalse(entries[0].kept)

        assertEquals(BackupKind.UNSYNCED, entries[1].kind)
        assertFalse(entries[1].isDirectory)
        assertEquals("Mundo dos", entries[1].worldName)
        assertEquals(2_000L, entries[1].createdAtMillis)
        assertEquals(Files.size(unsyncedZip), entries[1].sizeBytes)

        assertEquals(BackupKind.REPLACED, entries[2].kind)
        assertTrue(entries[2].isDirectory)
        assertEquals("Mundo uno", entries[2].worldName)
        assertEquals(1_000L, entries[2].createdAtMillis)
        assertEquals(14L, entries[2].sizeBytes)

        // directory size is stored in backups.json on first listing
        val metaText = Files.readString(dir.resolve("backups.json"))
        assertTrue(metaText.contains("Mundo_uno-anterior-20250101-120000"))
        assertTrue(metaText.contains("\"sizeBytes\":14"))
        assertFalse(Files.exists(dir.resolve("backups.json.tmp")))
    }

    @Test
    fun `retention defaults to 15, persists and coerces, bad json tolerated`() {
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { 1_000L }
        assertFalse(Files.exists(dir))
        assertEquals(15, store.retentionDays)
        assertTrue(store.list().isEmpty())
        assertFalse(Files.exists(dir))

        store.retentionDays = 30
        assertEquals(30, store.retentionDays)
        assertTrue(Files.readString(dir.resolve("backups.json")).contains("\"retentionDays\":30"))
        assertEquals(30, BackupStore(dir) { 1_000L }.retentionDays)

        store.retentionDays = 999
        assertEquals(365, store.retentionDays)
        assertEquals(365, BackupStore(dir) { 1_000L }.retentionDays)

        store.retentionDays = -10
        assertEquals(0, store.retentionDays)
        assertEquals(0, BackupStore(dir) { 1_000L }.retentionDays)
        assertFalse(Files.exists(dir.resolve("backups.json.tmp")))

        Files.writeString(dir.resolve("backups.json"), "{ this is not json")
        val broken = BackupStore(dir) { 1_000L }
        assertEquals(15, broken.retentionDays)
        assertTrue(broken.list().isEmpty())
    }

    @Test
    fun `prune deletes only expired not-kept entries`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { now }

        val expired = dir.resolve("Viejo-sin-subir-20250101-120000.zip")
        val fresh = dir.resolve("Nuevo-20250101-120000.zip")
        writeZip(expired, mapOf("level.dat" to ByteArray(12)))
        writeZip(fresh, mapOf("level.dat" to ByteArray(30)))
        Files.setLastModifiedTime(expired, FileTime.fromMillis(now - 20 * day))
        Files.setLastModifiedTime(fresh, FileTime.fromMillis(now - 5 * day))
        val expiredSize = Files.size(expired)

        val result = store.prune()
        assertEquals(1, result.count)
        assertEquals(expiredSize, result.bytes)
        assertFalse(Files.exists(expired))
        assertTrue(Files.exists(fresh))
        assertEquals(listOf(fresh.fileName.toString()), store.list().map { it.name })
    }

    @Test
    fun `setKept protects from prune and un-keeping expires it`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { now }

        val old = dir.resolve("Mundo_guardado-20250101-120000.zip")
        writeZip(old, mapOf("level.dat" to ByteArray(8)))
        Files.setLastModifiedTime(old, FileTime.fromMillis(now - 40 * day))

        store.setKept(old.fileName.toString(), true)
        val kept = store.list().single()
        assertTrue(kept.kept)
        assertNull(store.expiresAtMillis(kept))
        assertEquals(PruneResult(0, 0L), store.prune())
        assertTrue(Files.exists(old))

        store.setKept(kept.name, false)
        val unkept = store.list().single()
        assertFalse(unkept.kept)
        assertEquals(unkept.createdAtMillis + 15 * day, store.expiresAtMillis(unkept))
        val pruned = store.prune()
        assertEquals(1, pruned.count)
        assertEquals(unkept.sizeBytes, pruned.bytes)
        assertFalse(Files.exists(old))
    }

    @Test
    fun `retention 0 never auto-deletes`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { now }
        store.retentionDays = 0

        val old = dir.resolve("Muy_viejo-20240101-120000.zip")
        writeZip(old, mapOf("level.dat" to ByteArray(8)))
        Files.setLastModifiedTime(old, FileTime.fromMillis(now - 400 * day))

        val entry = store.list().single()
        assertNull(store.expiresAtMillis(entry))
        assertEquals(PruneResult(0, 0L), store.prune())
        assertTrue(Files.exists(old))

        store.retentionDays = 30
        assertNotNull(store.expiresAtMillis(store.list().single()))
    }

    @Test
    fun `delete removes directories recursively and zips, plus their metadata`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { now }

        val src = tmp.resolve("world-old")
        Files.createDirectories(src.resolve("region"))
        Files.write(src.resolve("region/a.mca"), byteArrayOf(1, 2, 3))
        Files.write(src.resolve("session.lock"), byteArrayOf(9))
        val adopted = store.adoptReplaced(src, "Mi mundo")

        val zip = dir.resolve("Paquete_extra-20250101-120000.zip")
        writeZip(zip, mapOf("level.dat" to ByteArray(6)))
        assertEquals(2, store.list().size)

        assertTrue(store.delete(adopted.fileName.toString()))
        assertFalse(Files.exists(adopted))
        assertTrue(store.delete(zip.fileName.toString()))
        assertFalse(Files.exists(zip))
        assertTrue(store.list().isEmpty())

        val metaText = Files.readString(dir.resolve("backups.json"))
        assertFalse(metaText.contains("Mi_mundo-anterior"))
        assertFalse(metaText.contains("Paquete_extra"))

        assertFalse(store.delete("no-existe.zip"))
        assertFalse(store.delete("../fuera"))
        assertFalse(store.delete(""))
    }

    @Test
    fun `adoptReplaced moves directory and caps at five not-kept per world`() {
        var now = 1_700_000_000_000L
        val dir = tmp.resolve("backups")
        val store = BackupStore(dir) { now }

        val src1 = tmp.resolve("src-1")
        Files.createDirectories(src1.resolve("region"))
        Files.write(src1.resolve("region/a.mca"), ByteArray(100) { 1 })
        Files.write(src1.resolve("session.lock"), byteArrayOf(9))

        val first = store.adoptReplaced(src1, "Mi mundo")
        assertEquals("Mi_mundo-anterior-${stamp(now)}", first.fileName.toString())
        assertEquals(dir.toAbsolutePath().normalize(), first.toAbsolutePath().normalize().parent)
        assertFalse(Files.exists(src1))
        assertFalse(Files.exists(first.resolve("session.lock")))
        assertTrue(Files.exists(first.resolve("region/a.mca")))

        val firstEntry = store.list().single()
        assertEquals(BackupKind.REPLACED, firstEntry.kind)
        assertTrue(firstEntry.isDirectory)
        assertEquals("Mi mundo", firstEntry.worldName)
        assertFalse(firstEntry.kept)
        assertEquals(now, firstEntry.createdAtMillis)
        assertEquals(100L, firstEntry.sizeBytes)

        // same timestamp collides: gets a -2 suffix
        val src2 = tmp.resolve("src-2")
        Files.createDirectories(src2)
        Files.write(src2.resolve("level.dat"), ByteArray(10))
        val second = store.adoptReplaced(src2, "Mi mundo")
        assertEquals("Mi_mundo-anterior-${stamp(now)}-2", second.fileName.toString())

        // a kept entry does not count toward the cap and survives
        store.setKept(first.fileName.toString(), true)

        val adopted = ArrayList<Path>()
        for (i in 3..7) {
            now += 1_000L
            val src = tmp.resolve("src-$i")
            Files.createDirectories(src)
            Files.write(src.resolve("level.dat"), ByteArray(10))
            adopted.add(store.adoptReplaced(src, "Mi mundo"))
        }

        val forWorld = store.list().filter { it.kind == BackupKind.REPLACED && it.worldName == "Mi mundo" }
        assertEquals(6, forWorld.size) // kept first + five not kept
        assertTrue(Files.exists(first))
        assertEquals(5, forWorld.count { !it.kept })
        assertFalse(Files.exists(second)) // oldest not-kept was auto-deleted
        for (p in adopted) assertTrue(Files.exists(p))
    }

    @Test
    fun `migrateLegacy moves permalan-old dirs and reads level name`() {
        val dir = tmp.resolve("backups")
        val saves = tmp.resolve("saves")
        val store = BackupStore(dir) { 1_700_000_000_000L }

        val withNbt = saves.resolve("MundoA.permalan-old")
        writeLevelDat(withNbt, "Mi mundo (copia anterior)")
        Files.write(withNbt.resolve("session.lock"), byteArrayOf(7))
        val nbtMtime = 1_600_000_000_000L
        Files.setLastModifiedTime(withNbt, FileTime.fromMillis(nbtMtime))

        val fallback = saves.resolve("PermaLAN-Mi_Mundo-abcd1234.permalan-old")
        Files.createDirectories(fallback.resolve("region"))
        Files.write(fallback.resolve("region/r.0.0.mca"), ByteArray(5))
        val fallbackMtime = 1_600_000_100_000L
        Files.setLastModifiedTime(fallback, FileTime.fromMillis(fallbackMtime))

        // unrelated entries in saves are left alone
        Files.createDirectories(saves.resolve("Mundo_normal"))
        Files.writeString(saves.resolve("Mundo_normal/level.dat"), "x")
        Files.writeString(saves.resolve("algo.permalan-old"), "not a dir")

        val moved = store.migrateLegacy(saves)
        assertEquals(2, moved)
        assertFalse(Files.exists(withNbt))
        assertFalse(Files.exists(fallback))
        assertTrue(Files.isDirectory(saves.resolve("Mundo_normal")))
        assertTrue(Files.exists(saves.resolve("algo.permalan-old")))

        val entries = store.list()
        assertEquals(2, entries.size)
        val fromNbt = entries.single { it.worldName == "Mi mundo" }
        assertEquals(BackupKind.REPLACED, fromNbt.kind)
        assertTrue(fromNbt.isDirectory)
        assertEquals(nbtMtime, fromNbt.createdAtMillis)
        assertFalse(Files.exists(fromNbt.path.resolve("session.lock")))
        val fromFallback = entries.single { it.worldName == "Mi_Mundo" }
        assertEquals(BackupKind.REPLACED, fromFallback.kind)
        assertEquals(fallbackMtime, fromFallback.createdAtMillis)
        assertTrue(Files.exists(fromFallback.path.resolve("region/r.0.0.mca")))
        assertEquals("Mi_mundo-anterior-${stamp(nbtMtime)}", fromNbt.name)
    }

    @Test
    fun `restoreAsWorld from a directory copies it and sets LevelName`() {
        val now = 1_700_000_000_000L
        val dir = tmp.resolve("backups")
        val saves = tmp.resolve("saves")
        val store = BackupStore(dir) { now }

        val src = tmp.resolve("src-world")
        writeLevelDat(src, "Viejo nombre")
        Files.createDirectories(src.resolve("region"))
        Files.write(src.resolve("region/r.0.0.mca"), ByteArray(9) { 2 })
        Files.write(src.resolve("session.lock"), byteArrayOf(1))
        val backup = store.adoptReplaced(src, "Mi mundo")
        val backupName = backup.fileName.toString()

        val levelId = store.restoreAsWorld(backupName, saves)
        assertEquals("Mi_mundo-copia-${stamp(now)}", levelId)
        val restored = saves.resolve(levelId)
        assertTrue(Files.isDirectory(restored))
        assertTrue(Files.exists(restored.resolve("region/r.0.0.mca")))
        assertFalse(Files.exists(restored.resolve("session.lock")))
        assertEquals("Mi mundo (copia ${display(now)})", readLevelName(restored))

        // backup stays intact and unchanged
        assertTrue(Files.isDirectory(backup))
        assertTrue(Files.exists(backup.resolve("region/r.0.0.mca")))
        assertEquals("Viejo nombre", readLevelName(backup))

        // second restore at the same instant gets a unique level id
        val secondId = store.restoreAsWorld(backupName, saves)
        assertEquals("Mi_mundo-copia-${stamp(now)}-2", secondId)
        assertTrue(Files.isDirectory(saves.resolve(secondId)))
    }

    @Test
    fun `restoreAsWorld from a zip extracts it and sets LevelName`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val saves = tmp.resolve("saves")
        val store = BackupStore(dir) { now }

        val zipName = "Mundo_Zip-sin-subir-20250606-060606.zip"
        val zip = dir.resolve(zipName)
        writeZip(
            zip,
            linkedMapOf(
                "level.dat" to levelDatBytes("Bueno"),
                "region/r.0.0.mca" to ByteArray(11) { 3 },
                "session.lock" to byteArrayOf(1),
            ),
        )
        val createdAt = now - 3 * day
        Files.setLastModifiedTime(zip, FileTime.fromMillis(createdAt))

        val entry = store.list().single()
        assertEquals(BackupKind.UNSYNCED, entry.kind)
        assertEquals("Mundo Zip", entry.worldName)
        assertEquals(createdAt, entry.createdAtMillis)

        val levelId = store.restoreAsWorld(zipName, saves)
        assertEquals("Mundo_Zip-copia-${stamp(now)}", levelId)
        val restored = saves.resolve(levelId)
        assertTrue(Files.isDirectory(restored))
        assertTrue(Files.exists(restored.resolve("region/r.0.0.mca")))
        assertFalse(Files.exists(restored.resolve("session.lock")))
        assertEquals("Mundo Zip (copia ${display(createdAt)})", readLevelName(restored))
        assertTrue(Files.exists(zip))
    }

    @Test
    fun `restoreAsWorld rejects zip entries escaping the target and cleans up`() {
        val now = 1_800_000_000_000L
        val dir = tmp.resolve("backups")
        val saves = tmp.resolve("saves")
        val store = BackupStore(dir) { now }

        val zip = dir.resolve("Malicioso-20250606-060606.zip")
        writeZip(
            zip,
            linkedMapOf(
                "level.dat" to levelDatBytes("X"),
                "../fuera.txt" to "oops".toByteArray(),
            ),
        )

        assertFailsWith<IOException> {
            store.restoreAsWorld(zip.fileName.toString(), saves)
        }
        assertFalse(Files.exists(tmp.resolve("fuera.txt")))
        assertTrue(Files.isDirectory(saves))
        assertEquals(0L, Files.list(saves).use { it.count() })
        assertFailsWith<IllegalArgumentException> {
            store.restoreAsWorld("no-existe", saves)
        }
    }
}
