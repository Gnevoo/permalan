// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.hopline.mods.InstalledMods
import dev.hopline.mods.ModSource
import dev.hopline.mods.SharedMod
import dev.hopline.mods.SharedModList
import dev.hopline.util.Json
import dev.hopline.util.toHex
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.util.AtomicFiles
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * The mods a friend can download to play in a world: `modsync.json`, signed by somebody who may manage them. It is a
 * file of its own because PermaLAN up to 1.3.11 rewrites mods.json with the mods of whoever hosts. Mods that are not on
 * Modrinth can be stored next to it, joined in as few files as possible: some clouds hold less than a hundred per world.
 */
class WorldMods(
    private val backend: StorageBackend,
    private val cloudId: String,
    /** The newest revision seen of each world, so that nobody can bring an old list back. */
    private val seenFile: Path,
    private val authority: ModListAuthority = ModListAuthority.current,
) {
    data class Blob(val name: String, val size: Long)

    /** What is signed. [stored]: where each mod starts, by SHA-512, in the [blobs] one after another. */
    data class Published(val revision: Long, val list: SharedModList, val blobs: List<Blob>, val stored: Map<String, Long>)

    private class Envelope(val v: Int? = null, val body: String? = null, val key: String? = null, val signature: String? = null)

    private class Body(
        val cloudId: String? = null,
        val revision: Long? = null,
        val list: String? = null,
        val blobs: List<Blob>? = null,
        val stored: Map<String, Long>? = null,
    )

    private val root = "worlds/$cloudId"
    private val path = "$root/modsync.json"

    /** The current list, or null when there is none to trust. */
    fun read(): Published? = try {
        backend.readSmall(path)?.let { open(it.bytes) }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Could not read the world's mod files: {}", e.toString())
        null
    }

    private fun open(bytes: ByteArray): Published? {
        val envelope = Json.compact.fromJson(String(bytes, Charsets.UTF_8), Envelope::class.java) ?: return null
        if (envelope.v != VERSION || envelope.key == null || envelope.signature == null) return null
        val body = Base64.getDecoder().decode(envelope.body ?: return null)
        if (!authority.verify(backend, cloudId, PURPOSE, body, ModListSignature(envelope.key, envelope.signature))) {
            PermaLan.LOG.warn("Ignoring a list of mod files that nobody allowed to signed")
            return null
        }
        val content = Json.compact.fromJson(String(body, Charsets.UTF_8), Body::class.java)
        val revision = content.revision ?: return null
        if (content.cloudId != cloudId) return null
        if (revision < lastSeen()) {
            PermaLan.LOG.warn("Ignoring an old list of mod files (revision {})", revision)
            return null
        }
        val list = SharedModList.fromJson(content.list.orEmpty().toByteArray(Charsets.UTF_8)) ?: return null
        val blobs = content.blobs.orEmpty()
        val total = blobs.sumOf { it.size }
        val sizes = list.mods.associate { it.sha512 to it.size }
        val stored = content.stored.orEmpty().filter { (hash, start) -> start >= 0 && sizes[hash]?.let { start + it <= total } == true }
        if (blobs.any { !BLOB_NAME.matches(it.name) || it.size <= 0 }) return null
        remember(revision)
        return Published(revision, list, blobs, stored)
    }

    /**
     * Makes [list] the world's, if this player may and it is not already so. Files stored before stay available. Returns
     * what the world has afterwards, or null when nothing could be published.
     */
    fun publish(list: SharedModList): Published? {
        val current = read()
        if (current != null && current.list == list) return current
        val hashes = list.mods.map { it.sha512 }.toSet()
        val stored = current?.stored.orEmpty().filterKeys { it in hashes }
        return write(list, if (stored.isEmpty()) emptyList() else current!!.blobs, stored)
    }

    /** Takes [ids] out of the world's list, if there is one and this player may. */
    fun remove(ids: Set<String>) {
        val list = read()?.list ?: return
        publish(list.copy(mods = list.mods.filter { it.id !in ids }))
    }

    /** Stores [files] in the cloud for friends to download, instead of the ones stored before, and publishes [list]. */
    fun store(list: SharedModList, files: List<Pair<SharedMod, Path>>, onBytes: (Long) -> Unit = {}): Published? {
        if (!authority.canManageMods(backend, cloudId)) return null
        val stored = LinkedHashMap<String, Long>()
        var start = 0L
        for ((mod, file) in files.distinctBy { it.first.sha512 }) {
            if (Files.size(file) != mod.size) throw IOException("$file changed")
            stored[mod.sha512] = start
            start += mod.size
        }
        val paths = files.distinctBy { it.first.sha512 }.map { it.second }
        val blobs = upload(paths, onBytes)
        return write(list, blobs, stored)
    }

    private fun upload(files: List<Path>, onBytes: (Long) -> Unit): List<Blob> {
        val blobs = ArrayList<Blob>()
        var done = 0L
        val part = Files.createTempFile("permalan-mods", ".bin")
        try {
            java.io.SequenceInputStream(java.util.Collections.enumeration(files.map(::LazyInput))).use { all ->
                while (true) {
                    val size = copyUpTo(all, part, backend.maxBlobBytes)
                    if (size == 0L) break
                    // The content names it, so the same files are never uploaded twice.
                    val name = sha256(part) + ".bin"
                    if (backend.list("$root/$FOLDER/").none { it.path.endsWith("/$name") && it.size == size }) {
                        backend.upload("$root/$FOLDER/$name", part) { onBytes(done + it) }
                    }
                    blobs.add(Blob(name, size))
                    done += size
                    onBytes(done)
                }
            }
        } finally {
            Files.deleteIfExists(part)
        }
        return blobs
    }

    private fun write(list: SharedModList, blobs: List<Blob>, stored: Map<String, Long>): Published? {
        repeat(3) {
            val before = backend.readSmall(path)
            val revision = maxOf(lastSeen(), before?.let { runCatching { open(it.bytes) }.getOrNull() }?.revision ?: 0L) + 1
            val body = Json.compact.toJson(Body(cloudId, revision, String(list.toJson(), Charsets.UTF_8), blobs, stored)).toByteArray(Charsets.UTF_8)
            val signature = authority.sign(backend, cloudId, PURPOSE, body) ?: return null
            val envelope = Envelope(VERSION, Base64.getEncoder().encodeToString(body), signature.key, signature.signature)
            val result = backend.writeIfMatch(path, Json.compact.toJson(envelope).toByteArray(Charsets.UTF_8), before?.etag)
            if (result is CasResult.Ok) {
                remember(revision)
                deleteUnused(blobs)
                return Published(revision, list, blobs, stored)
            }
        }
        throw IOException("modsync.json changed concurrently")
    }

    /** The files no list needs any more would fill the cloud: the cleanup of old copies only knows the world's own. */
    private fun deleteUnused(used: List<Blob>) {
        val names = used.map { it.name }.toSet()
        try {
            backend.list("$root/$FOLDER/").filter { it.path.substringAfterLast('/') !in names }.forEach { backend.delete(it.path) }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not delete old mod files from the cloud: {}", e.toString())
        }
    }

    /** The files stored with [published]. */
    fun source(published: Published): ModSource = object : ModSource {
        override fun has(mod: SharedMod) = mod.sha512 in published.stored

        override fun open(mod: SharedMod): InputStream = StoredInput(published, published.stored.getValue(mod.sha512), mod.size)
    }

    /** Reads a stretch of the blobs as if they were one file. */
    private inner class StoredInput(private val published: Published, private var at: Long, private var left: Long) : InputStream() {
        private var chunk = ByteArray(0)
        private var next = 0

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (next == chunk.size && !fill()) return -1
            val n = minOf(length, chunk.size - next)
            chunk.copyInto(bytes, offset, next, next + n)
            next += n
            return n
        }

        private fun fill(): Boolean {
            if (left == 0L) return false
            var start = 0L
            val blob = published.blobs.first { b -> (at < start + b.size).also { if (!it) start += b.size } }
            val size = minOf(left, start + blob.size - at, READ_BYTES).toInt()
            chunk = backend.readRange("$root/$FOLDER/${blob.name}", at - start, size)
            if (chunk.isEmpty()) throw IOException("${blob.name} is shorter than announced")
            next = 0
            at += chunk.size
            left -= chunk.size
            return true
        }
    }

    /** Opened when its turn comes: a modpack can have more files than may be open at once. */
    private class LazyInput(private val file: Path) : InputStream() {
        private val input by lazy { Files.newInputStream(file) }
        override fun read(): Int = input.read()
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length)
        override fun close() = input.close()
    }

    private fun lastSeen(): Long = seen()[cloudId] ?: 0L

    private fun seen(): Map<String, Long> = try {
        if (!Files.exists(seenFile)) emptyMap() else {
            val json = Json.compact.fromJson(String(Files.readAllBytes(seenFile), Charsets.UTF_8), com.google.gson.JsonObject::class.java)
            json.entrySet().associate { it.key to it.value.asLong }
        }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Ignoring the unreadable {}: {}", seenFile.fileName, e.toString())
        emptyMap()
    }

    private fun remember(revision: Long) = synchronized(SEEN_LOCK) {
        val all = seen()
        if ((all[cloudId] ?: 0L) >= revision) return
        AtomicFiles.writeAtomic(seenFile, Json.compact.toJson(all + (cloudId to revision)))
    }

    companion object {
        const val PURPOSE = "permalan-modsync-v1"
        private const val VERSION = 1
        private const val FOLDER = "modfiles"
        private const val READ_BYTES = 4L shl 20
        private val BLOB_NAME = Regex("[0-9a-f]{64}\\.bin")
        private val SEEN_LOCK = Any()

        /** This game's mods as others need them. Reads every jar the first time. */
        fun installed(): SharedModList = PermaLan.neverComparedModIds().let { never -> InstalledMods.shared { jar -> jar.ids.all(never::contains) } }

        fun of(gameDir: Path, backend: StorageBackend, cloudId: String): WorldMods =
            WorldMods(backend, cloudId, gameDir.resolve("permalan").resolve("mod-lists.json"))

        private fun copyUpTo(input: InputStream, target: Path, max: Long): Long {
            var size = 0L
            Files.newOutputStream(target).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (size < max) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), max - size).toInt())
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    size += n
                }
            }
            return size
        }

        private fun sha256(file: Path): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().toHex()
        }
    }
}
