// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.backup

import dev.hopline.compat.compoundOrEmpty
import dev.hopline.compat.stringOr
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import dev.hopline.util.Json
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo

enum class BackupKind { REPLACED, UNSYNCED, MODS }

data class BackupEntry(
    val name: String,            // file/dir name inside the backups dir (unique id)
    val path: Path,
    val kind: BackupKind,
    val isDirectory: Boolean,
    val createdAtMillis: Long,
    val sizeBytes: Long,
    val kept: Boolean,
    val worldName: String,       // human world name
)

data class PruneResult(val count: Int, val bytes: Long)

/** JSON shape of backups.json (nullable fields so missing values fall back instead of turning into 0/false). */
private data class StoredMetaJson(
    val retentionDays: Int? = null,
    val entries: Map<String, StoredEntryJson?>? = null,
)

private data class StoredEntryJson(
    val createdAt: Long? = null,
    val kept: Boolean? = null,
    val worldName: String? = null,
    val sizeBytes: Long? = null,
)

private class MetaState(
    var retentionDays: Int,
    val entries: MutableMap<String, StoredEntryJson>,
)

private const val META_FILE = "backups.json"
private const val DEFAULT_RETENTION_DAYS = 15
private const val MAX_RETENTION_DAYS = 365
private const val MILLIS_PER_DAY = 86_400_000L
private const val MAX_REPLACED_PER_WORLD = 5
private const val LEGACY_SUFFIX = ".permalan-old"
private const val LEGACY_DISPLAY_SUFFIX = " (copia anterior)"
private const val UNSYNCED_TAG = "-sin-subir-"
private const val ANTERIOR_TAG = "-anterior"
private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
private val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
private val TRAILING_STAMP = Regex("-\\d{8}-\\d{6}(-\\d+)?$")
private val TRAILING_TAG = Regex("-(sin-subir|anterior)$")
private val LEGACY_HEX_SUFFIX = Regex("-[0-9a-fA-F]{8}$")

/**
 * Local backup manager for `<gameDir>/permalan/backups`.
 *
 * Backups are the direct children of [dir]: directories are replaced worlds (REPLACED), zips whose name
 * contains "-sin-subir-" are unsynced-world backups (UNSYNCED) and any other zip is a MODS backup.
 * Metadata (retention, creation time, kept flag, world name, size) lives in `dir/backups.json`.
 */
class BackupStore(val dir: Path, private val clock: () -> Long = System::currentTimeMillis) {
    private val gson = Json.default
    private val metaFile: Path = dir.resolve(META_FILE)

    /** Days before a not-kept backup expires. Persisted; default 15; 0 = never auto-delete. Coerced to 0..365. */
    var retentionDays: Int
        get() = synchronized(this) { readMeta().retentionDays }
        set(value) {
            synchronized(this) {
                val coerced = value.coerceIn(0, MAX_RETENTION_DAYS)
                val meta = readMeta()
                meta.retentionDays = coerced
                writeMeta(meta)
            }
        }

    /** All backups, newest first. Never throws on a corrupt backups.json (treated as empty metadata). */
    @Synchronized
    fun list(): List<BackupEntry> {
        if (!Files.isDirectory(dir)) return emptyList()
        val meta = readMeta()
        var metaChanged = false
        val result = ArrayList<BackupEntry>()
        try {
            Files.newDirectoryStream(dir).use { stream ->
                for (path in stream) {
                    val name = path.fileName?.toString() ?: continue
                    if (name == META_FILE || name.startsWith(".") || name.endsWith(".tmp")) continue
                    val isDir = Files.isDirectory(path)
                    val isZip = !isDir && name.endsWith(".zip") && Files.isRegularFile(path)
                    if (!isDir && !isZip) continue

                    val kind = when {
                        isDir -> BackupKind.REPLACED
                        name.contains(UNSYNCED_TAG) -> BackupKind.UNSYNCED
                        else -> BackupKind.MODS
                    }
                    val stored = meta.entries[name]
                    val createdAt = stored?.createdAt ?: lastModifiedMillis(path)
                    val kept = stored?.kept ?: false
                    val worldName = stored?.worldName?.takeIf { it.isNotBlank() } ?: deriveWorldName(name)
                    val sizeBytes: Long = if (isDir) {
                        val storedSize = stored?.sizeBytes
                        if (storedSize != null) {
                            storedSize
                        } else {
                            val walked = sizeOf(path)
                            meta.entries[name] = StoredEntryJson(createdAt, kept, worldName, walked)
                            metaChanged = true
                            walked
                        }
                    } else {
                        fileSize(path)
                    }
                    result.add(BackupEntry(name, path, kind, isDir, createdAt, sizeBytes, kept, worldName))
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Backups: could not list {}: {}", dir, e.toString())
        }
        if (metaChanged) {
            try {
                writeMeta(meta)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Backups: could not save metadata in {}: {}", dir, e.toString())
            }
        }
        result.sortWith(compareByDescending<BackupEntry> { it.createdAtMillis }.thenBy { it.name })
        return result
    }

    /** Expiry time in epoch millis, or null when the entry is kept or retention is disabled (0). */
    fun expiresAtMillis(entry: BackupEntry): Long? {
        if (entry.kept) return null
        val days = retentionDays
        if (days <= 0) return null
        return entry.createdAtMillis + days.toLong() * MILLIS_PER_DAY
    }

    @Synchronized
    fun setKept(name: String, kept: Boolean) {
        val entry = list().firstOrNull { it.name == name } ?: return
        val meta = readMeta()
        meta.entries[name] = StoredEntryJson(
            createdAt = entry.createdAtMillis,
            kept = kept,
            worldName = entry.worldName,
            sizeBytes = entry.sizeBytes,
        )
        writeMeta(meta)
    }

    /** Deletes the zip or the whole directory, plus its metadata. Returns true if something was deleted. */
    @Synchronized
    fun delete(name: String): Boolean {
        val base = dir.toAbsolutePath().normalize()
        val target = base.resolve(name).normalize()
        if (name.isEmpty() || target.parent != base) return false
        var deleted = false
        if (Files.exists(target)) {
            if (Files.isDirectory(target)) AtomicFiles.deleteRecursively(target) else Files.deleteIfExists(target)
            deleted = true
        }
        val meta = readMeta()
        if (meta.entries.remove(name) != null) writeMeta(meta)
        return deleted
    }

    /** Deletes every not-kept entry whose expiry time has passed. */
    @Synchronized
    fun prune(): PruneResult {
        val now = clock()
        var count = 0
        var bytes = 0L
        for (entry in list()) {
            if (entry.kept) continue
            val expires = expiresAtMillis(entry) ?: continue
            if (expires <= now && delete(entry.name)) {
                count++
                bytes += entry.sizeBytes
            }
        }
        return PruneResult(count, bytes)
    }

    /**
     * Moves a replaced world directory into the backups dir as `<safe>-anterior-<yyyyMMdd-HHmmss>` (uniquified with
     * -2, -3...), records its metadata and keeps at most 5 not-kept REPLACED backups per world name.
     */
    @Synchronized
    fun adoptReplaced(oldWorldDir: Path, worldName: String): Path =
        adopt(oldWorldDir, worldName, clock())

    /**
     * Moves legacy `<name>.permalan-old` world directories out of the saves dir into the backups dir.
     * Returns how many were moved; per-directory errors are logged and skipped.
     */
    @Synchronized
    fun migrateLegacy(savesDir: Path): Int {
        if (!Files.isDirectory(savesDir)) return 0
        val legacyDirs = ArrayList<Path>()
        try {
            Files.newDirectoryStream(savesDir).use { stream ->
                for (p in stream) {
                    val n = p.fileName?.toString() ?: continue
                    if (n.endsWith(LEGACY_SUFFIX) && Files.isDirectory(p)) legacyDirs.add(p)
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Backups: could not scan {} for legacy worlds: {}", savesDir, e.toString())
            return 0
        }
        legacyDirs.sortBy { it.fileName.toString() }
        var moved = 0
        for (legacyDir in legacyDirs) {
            try {
                val createdAt = lastModifiedMillis(legacyDir)
                val worldName = legacyWorldName(legacyDir)
                adopt(legacyDir, worldName, createdAt)
                moved++
            } catch (e: Exception) {
                PermaLan.LOG.warn("Backups: could not migrate legacy world {}: {}", legacyDir, e.toString())
            }
        }
        return moved
    }

    /**
     * Restores a backup as a new world directory in [savesDir] (`<safe>-copia-<yyyyMMdd-HHmmss>`, unique) and
     * rewrites level.dat's LevelName to "<worldName> (copia dd/MM/yyyy HH:mm)". Returns the new level id.
     */
    @Synchronized
    fun restoreAsWorld(name: String, savesDir: Path): String {
        val entry = list().firstOrNull { it.name == name }
            ?: throw IllegalArgumentException("Backup not found: $name")
        val baseName = "${sanitize(entry.worldName)}-copia-${stampOf(clock())}"
        Files.createDirectories(savesDir)
        val levelId = freeChildName(savesDir, baseName)
        val newDir = savesDir.resolve(levelId)
        try {
            if (entry.isDirectory) {
                copyRecursively(entry.path, newDir)
            } else {
                unzipBackup(entry.path, newDir)
            }
            Files.deleteIfExists(newDir.resolve("session.lock"))
            setWorldLevelName(newDir.resolve("level.dat"), entry.worldName, entry.createdAtMillis)
            return levelId
        } catch (e: Exception) {
            if (Files.exists(newDir)) {
                try {
                    AtomicFiles.deleteRecursively(newDir)
                } catch (cleanupError: Exception) {
                    e.addSuppressed(cleanupError)
                }
            }
            throw e
        }
    }

    // ---- internals ----

    /** [baseName], or the first of "baseName-2", "baseName-3"… that does not exist in [parent]. */
    private fun freeChildName(parent: Path, baseName: String): String =
        generateSequence(2) { it + 1 }
            .map { "$baseName-$it" }
            .let { sequenceOf(baseName) + it }
            .first { !Files.exists(parent.resolve(it)) }

    private fun adopt(oldWorldDir: Path, worldName: String, createdAt: Long): Path {
        Files.createDirectories(dir)
        val baseName = "${sanitize(worldName)}$ANTERIOR_TAG-${stampOf(createdAt)}"
        val targetName = freeChildName(dir, baseName)
        val target = dir.resolve(targetName)
        dev.permalan.util.AtomicFiles.moveFolder(oldWorldDir, target)
        try {
            Files.deleteIfExists(target.resolve("session.lock"))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Backups: could not delete session.lock in {}: {}", target, e.toString())
        }
        val size = sizeOf(target)
        val meta = readMeta()
        meta.entries[targetName] = StoredEntryJson(createdAt, false, worldName, size)
        writeMeta(meta)
        capReplaced(worldName)
        return target
    }

    private fun capReplaced(worldName: String) {
        val candidates = list()
            .filter { it.kind == BackupKind.REPLACED && !it.kept && it.worldName == worldName }
            .sortedWith(compareBy<BackupEntry> { it.createdAtMillis }.thenBy { it.name })
        val extra = candidates.size - MAX_REPLACED_PER_WORLD
        if (extra <= 0) return
        for (i in 0 until extra) {
            delete(candidates[i].name)
        }
    }

    private fun legacyWorldName(legacyDir: Path): String {
        try {
            val levelDat = legacyDir.resolve("level.dat")
            if (Files.isRegularFile(levelDat)) {
                val root = dev.hopline.compat.readNbtFile(levelDat)
                val levelName = root.compoundOrEmpty("Data").stringOr("LevelName", "")
                if (levelName.isNotBlank()) {
                    return levelName.removeSuffix(LEGACY_DISPLAY_SUFFIX).trim()
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Backups: could not read level.dat of {}: {}", legacyDir, e.toString())
        }
        val dirName = legacyDir.fileName?.toString() ?: ""
        return dirName
            .removeSuffix(LEGACY_SUFFIX)
            .removePrefix("PermaLAN-")
            .replace(LEGACY_HEX_SUFFIX, "")
    }

    private fun copyRecursively(source: Path, target: Path) {
        val sourceRoot = source.toAbsolutePath().normalize()
        val targetRoot = target.toAbsolutePath().normalize()
        Files.createDirectories(targetRoot)
        Files.walk(sourceRoot).use { stream ->
            stream.forEach { src ->
                val rel = sourceRoot.relativize(src)
                val dest = if (rel.toString().isEmpty()) targetRoot else targetRoot.resolve(rel.toString())
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dest)
                } else if (Files.isRegularFile(src)) {
                    dest.parent?.let { Files.createDirectories(it) }
                    Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private fun unzipBackup(zip: Path, targetDir: Path) {
        val targetRoot = targetDir.toAbsolutePath().normalize()
        Files.createDirectories(targetRoot)
        ZipInputStream(Files.newInputStream(zip)).use { zis ->
            while (true) {
                val zipEntry = zis.nextEntry ?: break
                try {
                    val rel = zipEntry.name.replace('\\', '/')
                    val unsafeSegment = rel.startsWith("/") || rel.contains(':') || rel.split('/').any { it == ".." }
                    val out = if (unsafeSegment) null else targetRoot.resolve(rel).normalize()
                    if (out == null || !out.startsWith(targetRoot) || out == targetRoot) {
                        throw IOException("Rejected unsafe zip entry: ${zipEntry.name}")
                    }
                    if (zipEntry.isDirectory) {
                        Files.createDirectories(out)
                    } else {
                        out.parent?.let { Files.createDirectories(it) }
                        Files.newOutputStream(out).use { os -> zis.copyTo(os) }
                    }
                } finally {
                    zis.closeEntry()
                }
            }
        }
    }

    /** The Singleplayer name a backup gets when recovered: "<world> (copia dd/MM/yyyy HH:mm)". */
    fun restoredDisplayName(worldName: String, createdAtMillis: Long): String =
        "$worldName (copia ${DISPLAY_DATE.format(Instant.ofEpochMilli(createdAtMillis).atZone(ZoneId.systemDefault()))})"

    private fun setWorldLevelName(levelDat: Path, worldName: String, createdAtMillis: Long) {
        if (!Files.isRegularFile(levelDat)) throw IOException("Backup has no level.dat: $levelDat")
        val display = restoredDisplayName(worldName, createdAtMillis)
        val root = dev.hopline.compat.readNbtFile(levelDat)
        val data = root.compoundOrEmpty("Data")
        data.putString("LevelName", display)
        root.put("Data", data)
        dev.hopline.compat.writeNbtFile(root, levelDat)
    }

    private fun readMeta(): MetaState {
        val fallback = MetaState(DEFAULT_RETENTION_DAYS, LinkedHashMap())
        if (!Files.isRegularFile(metaFile)) return fallback
        return try {
            val parsed = Files.newBufferedReader(metaFile, StandardCharsets.UTF_8).use { reader ->
                gson.fromJson(reader, StoredMetaJson::class.java)
            }
            if (parsed == null) return fallback
            val entries = LinkedHashMap<String, StoredEntryJson>()
            parsed.entries?.forEach { (key, value) -> if (value != null) entries[key] = value }
            MetaState((parsed.retentionDays ?: DEFAULT_RETENTION_DAYS).coerceIn(0, MAX_RETENTION_DAYS), entries)
        } catch (e: Exception) {
            fallback
        }
    }

    private fun writeMeta(meta: MetaState) {
        Files.createDirectories(dir)
        val json = StoredMetaJson(retentionDays = meta.retentionDays, entries = meta.entries.toMap())
        AtomicFiles.writeAtomic(metaFile, gson.toJson(json))
    }

    private fun sizeOf(root: Path): Long {
        var total = 0L
        try {
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { total += fileSize(it) }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Backups: could not measure {}: {}", root, e.toString())
        }
        return total
    }

    private fun fileSize(path: Path): Long = try {
        Files.size(path)
    } catch (_: Exception) {
        0L
    }

    private fun lastModifiedMillis(path: Path): Long = try {
        Files.getLastModifiedTime(path).toMillis()
    } catch (_: Exception) {
        0L
    }

    private fun sanitize(worldName: String): String = worldName
        .map { ch -> if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '.' || ch == '_' || ch == '-') ch else '_' }
        .joinToString("")
        .take(60)
        .ifEmpty { "world" }

    private fun stampOf(millis: Long): String =
        STAMP.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

    private fun deriveWorldName(name: String): String {
        var n = if (name.endsWith(".zip")) name.removeSuffix(".zip") else name
        n = TRAILING_STAMP.replace(n, "")
        while (TRAILING_TAG.containsMatchIn(n)) n = TRAILING_TAG.replace(n, "")
        return n.replace('_', ' ')
    }
}
