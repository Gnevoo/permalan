// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.Quota
import dev.permalan.cloud.RemoteFile
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.Versioned
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/**
 * A path filesystem emulated on a FIXED pool of Drive files ("boxes") that the world's creator made.
 * Every player uses their own `drive.file` token, granted per file through the Google Picker, so no
 * virtual path may ever need a new Drive file: creating a path claims a free box in the directory.
 *
 * Directory (`dir` box, CAS-protected): `{"v":1,"files":{path:{"box":id,"size":n,"at":ms}},"quota":{...}}`.
 * `size == -1` marks a reservation (two-phase allocate, see [allocate]); readers treat it as absent.
 * Virtual etag = `"<boxId>:<driveVersion>"`.
 */
class BoxedDriveBackend(
    private val files: BoxFiles,
    private val index: BoxIndex,
    private val isCreator: Boolean = false,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) : StorageBackend {

    override val id: String = PROVIDER_ID
    override val maxBlobBytes: Long get() = 512L shl 20
    override val uploadParallelism: Int get() = 2
    override val downloadParallelism: Int get() = 4
    override val readsParts: Boolean get() = true

    private data class Entry(val box: String, val size: Long, val at: Long)
    private data class Dir(val version: String, val entries: Map<String, Entry>, val quota: Quota?)

    private val gson = Gson()
    private val random = SecureRandom()
    private val lock = Any()
    @Volatile private var cached: Dir? = null
    @Volatile private var cachedAt = 0L
    private val pool: Set<String> = index.boxes.toSet()

    // ---------------- directory ----------------

    private fun readDir(): Dir {
        val (bytes, version) = files.read(index.dir) ?: throw IOException("gboxes: directory missing")
        val d = parseDir(version, bytes)
        cached = d
        cachedAt = clock()
        return d
    }

    private fun dirFor(path: String, fresh: Boolean = false): Dir {
        // A box can be reused by another path after a delete, so the cached directory is trusted only
        // briefly (enough for list() -> download() and for lease polling bursts).
        val c = cached
        if (!fresh && c != null && clock() - cachedAt < CACHE_TTL_MS && c.entries[path]?.let { it.size >= 0 } == true) return c
        return readDir()
    }

    private fun parseDir(version: String, bytes: ByteArray): Dir {
        if (bytes.isEmpty()) return Dir(version, emptyMap(), null)
        val root = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
        val out = LinkedHashMap<String, Entry>()
        root.getAsJsonObject("files")?.entrySet()?.forEach { (p, v) ->
            val o = v.asJsonObject
            out[p] = Entry(o["box"].asString, o["size"].asLong, o["at"]?.asLong ?: 0L)
        }
        val q = root.getAsJsonObject("quota")?.let { Quota(it["total"].asLong, it["used"].asLong) }
        return Dir(version, out, q)
    }

    private fun encodeDir(entries: Map<String, Entry>, quota: Quota?): ByteArray {
        val root = JsonObject()
        root.addProperty("v", 1)
        val fo = JsonObject()
        for ((p, e) in entries.toSortedMap()) {
            val o = JsonObject()
            o.addProperty("box", e.box); o.addProperty("size", e.size); o.addProperty("at", e.at)
            fo.add(p, o)
        }
        root.add("files", fo)
        if (quota != null) {
            val q = JsonObject(); q.addProperty("total", quota.totalBytes); q.addProperty("used", quota.usedBytes)
            root.add("quota", q)
        }
        return gson.toJson(root).toByteArray(Charsets.UTF_8)
    }

    /** Applies [change] to a fresh directory with CAS, retrying on conflicts. [change] returns null to abort. */
    private fun <T> updateDir(what: String, change: (Dir) -> Pair<Map<String, Entry>, T>?): T? {
        repeat(MAX_DIR_TRIES) { attempt ->
            val d = readDir()
            val (entries, result) = change(d) ?: return null
            val quota = if (isCreator) runCatching { files.quota() }.getOrNull() ?: d.quota else d.quota
            when (val r = files.casById(index.dir, encodeDir(entries, quota), d.version)) {
                is BoxCas.Ok -> { cached = Dir(r.version, entries, quota); cachedAt = clock(); return result }
                is BoxCas.Conflict -> sleeper(100L + random.nextInt(400) + attempt * 200L)
            }
        }
        throw IOException("gboxes: directory busy ($what)")
    }

    private fun visible(e: Entry?): Entry? = e?.takeIf { it.size >= 0 }

    private fun etag(box: String, version: String) = "$box:$version"

    // ---------------- allocation ----------------

    /**
     * Two-phase claim so two writers never share a box: (1) reserve a random free box for [path] in the
     * directory (size -1), (2) write the content, (3) publish the size. Returns the new virtual etag, or
     * Conflict when [path] already exists.
     */
    private fun allocate(path: String, write: (box: String) -> String, size: Long): CasResult {
        val now = clock()
        val reserved = updateDir("reserve $path") { d ->
            val existing = d.entries[path]
            if (existing != null && (existing.size >= 0 || now - existing.at < STALE_RESERVATION_MS)) {
                return@updateDir null
            }
            val used = d.entries.filter { (p, e) -> p != path && (e.size >= 0 || now - e.at < STALE_RESERVATION_MS) }
                .values.map { it.box }.toSet()
            val free = pool.filter { it !in used }
            if (free.isEmpty()) throw IOException("gboxes: world storage is full (${pool.size} boxes)")
            val box = free[random.nextInt(free.size)]
            (d.entries + (path to Entry(box, -1, now))) to box
        }
        if (reserved == null) {
            val e = visible(readDir().entries[path])
            val cur = e?.let { box -> files.meta(box.box)?.let { etag(box.box, it.token) } }
            return CasResult.Conflict(cur)
        }
        val version = write(reserved)
        updateDir("publish $path") { d ->
            val mine = d.entries[path]
            if (mine == null || mine.box != reserved) throw IOException("gboxes: reservation for $path lost")
            (d.entries + (path to Entry(reserved, size, clock()))) to Unit
        }
        return CasResult.Ok(etag(reserved, version))
    }

    // ---------------- StorageBackend ----------------

    override fun readSmall(path: String): Versioned? {
        val e = visible(dirFor(path).entries[path]) ?: visible(readDir().entries[path]) ?: return null
        val (bytes, version) = files.read(e.box) ?: return null
        return Versioned(bytes, etag(e.box, version))
    }

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
        if (expectedEtag == null) return allocate(path, { box -> files.overwrite(box, bytes) }, bytes.size.toLong())
        val e = visible(dirFor(path).entries[path]) ?: visible(readDir().entries[path]) ?: return CasResult.Conflict(null)
        val box = expectedEtag.substringBefore(':')
        val version = expectedEtag.substringAfter(':', "")
        if (box != e.box) return CasResult.Conflict(files.meta(e.box)?.let { etag(e.box, it.token) })
        return when (val r = files.casById(e.box, bytes, version)) {
            // The directory keeps the size from creation: small mutable files (lease.json) would otherwise
            // need a directory write per heartbeat. Only list() reports it, and callers list packs/manifests.
            is BoxCas.Ok -> CasResult.Ok(etag(e.box, r.version))
            is BoxCas.Conflict -> CasResult.Conflict(r.currentVersion?.let { etag(e.box, it) })
        }
    }

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val size = Files.size(file)
        val e = visible(readDir().entries[path])
        if (e != null) {
            files.overwriteFile(e.box, file, progress)
            if (e.size != size) updateDir("size $path") { d -> d.entries[path]?.let { cur -> (d.entries + (path to cur.copy(size = size))) to Unit } }
            return
        }
        when (val r = allocate(path, { box -> files.overwriteFile(box, file, progress) }, size)) {
            is CasResult.Ok -> Unit
            is CasResult.Conflict -> upload(path, file, progress) // appeared meanwhile: overwrite it
        }
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray {
        val e = visible(dirFor(path).entries[path]) ?: throw IOException("gboxes: no such file $path")
        return files.readRange(e.box, offset, length)
    }

    override fun download(path: String, target: Path) {
        val e = visible(dirFor(path).entries[path]) ?: throw IOException("gboxes: no such file $path")
        files.download(e.box, target)
    }

    override fun list(prefix: String): List<RemoteFile> {
        val norm = prefix.trimEnd('/')
        return readDir().entries
            .filter { (p, e) -> e.size >= 0 && (norm.isEmpty() || p == norm || p.startsWith("$norm/")) }
            .map { (p, e) -> RemoteFile(p, e.size, "${e.box}:") }
    }

    override fun delete(path: String) {
        val removed = updateDir("delete $path") { d ->
            val e = d.entries[path] ?: return@updateDir null
            (d.entries - path) to e.box
        } ?: return
        runCatching { files.overwrite(removed, ByteArray(0)) }
    }

    override fun quota(): Quota {
        if (isCreator) return files.quota()
        return (cached ?: readDir()).quota ?: Quota(Long.MAX_VALUE / 2, 0)
    }

    override fun serverTimeMillis(): Long = files.serverTimeMillis()

    /** For a world that has been deleted: its folder in Drive goes too, unless anything but [mark] is still in the boxes. */
    fun discard(mark: String): Boolean {
        if (!isCreator || readDir().entries.keys.any { it != mark }) return false
        files.trash(index.folder)
        return true
    }

    /** Number of free boxes, for UI. */
    fun freeBoxes(): Int {
        val d = readDir()
        val now = clock()
        val used = d.entries.values.filter { it.size >= 0 || now - it.at < STALE_RESERVATION_MS }.map { it.box }.toSet()
        return pool.count { it !in used }
    }

    companion object {
        const val PROVIDER_ID = "gboxes"
        /** dir + boxes must fit one Google Picker selection (max 100 files). */
        const val POOL_SIZE = 96
        private const val MAX_DIR_TRIES = 12
        private const val STALE_RESERVATION_MS = 10 * 60_000L
        private const val CACHE_TTL_MS = 3_000L
    }
}
