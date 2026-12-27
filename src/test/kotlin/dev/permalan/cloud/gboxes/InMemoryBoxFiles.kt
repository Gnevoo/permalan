// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import dev.permalan.cloud.Quota
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/**
 * Thread-safe in-memory [BoxFiles] fake for tests.
 *
 * Every file id maps to (bytes, version, nonce). Versions are monotonically increasing integers
 * rendered as strings; the nonce is the per-write CAS token, returned by [read], [overwrite] and
 * [casById]. [casById] is an atomic compare of the nonce under a lock (no settle wait).
 */
class InMemoryBoxFiles : BoxFiles {

    private data class Slot(val bytes: ByteArray, val version: Int, val nonce: String)

    private val lock = Any()
    private val slots = HashMap<String, Slot>()
    private val folders = HashSet<String>()
    private val anyoneReader = HashSet<String>()
    private val permissions = HashMap<String, MutableList<Pair<String, String>>>()
    private val random = SecureRandom()
    private var nonceCounter = 0
    private var permissionCounter = 0

    /** Number of [casById] calls. */
    @Volatile
    var casCalls: Int = 0
        private set

    /** Number of [read] calls. */
    @Volatile
    var reads: Int = 0
        private set

    /** Number of [overwrite] calls. */
    @Volatile
    var overwrites: Int = 0
        private set

    private fun newIdLocked(): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        while (true) {
            val sb = StringBuilder("id")
            repeat(12) { sb.append(alphabet[random.nextInt(alphabet.length)]) }
            val id = sb.toString()
            if (id !in slots && id !in folders) return id
        }
    }

    private fun newNonceLocked(): String = "nonce-" + (++nonceCounter)

    private fun requireSlotLocked(id: String): Slot =
        slots[id] ?: throw IOException("in-memory box not found: $id")

    override fun meta(id: String): BoxMeta? = synchronized(lock) {
        slots[id]?.let { BoxMeta(id, it.version.toString(), it.bytes.size.toLong(), it.nonce) }
    }

    override fun read(id: String): Pair<ByteArray, String>? = synchronized(lock) {
        reads++
        slots[id]?.let { it.bytes.copyOf() to it.nonce }
    }

    override fun readRange(id: String, offset: Long, length: Int): ByteArray = synchronized(lock) {
        val bytes = requireSlotLocked(id).bytes
        val size = bytes.size.toLong()
        val from = offset.coerceIn(0L, size).toInt()
        val to = (from + length.coerceAtLeast(0)).coerceAtMost(bytes.size).toInt()
        if (from >= to) ByteArray(0) else bytes.copyOfRange(from, to)
    }

    override fun download(id: String, target: Path) {
        val bytes = synchronized(lock) { requireSlotLocked(id).bytes.copyOf() }
        Files.write(target, bytes)
    }

    override fun overwrite(id: String, bytes: ByteArray): String = synchronized(lock) {
        overwrites++
        val current = requireSlotLocked(id)
        val next = Slot(bytes.copyOf(), current.version + 1, newNonceLocked())
        slots[id] = next
        next.nonce
    }

    override fun overwriteFile(id: String, file: Path, progress: (Long) -> Unit): String {
        val bytes = Files.readAllBytes(file)
        val version = overwrite(id, bytes)
        progress(bytes.size.toLong())
        return version
    }

    override fun casById(id: String, bytes: ByteArray, expectedVersion: String): BoxCas = synchronized(lock) {
        casCalls++
        val current = slots[id] ?: return@synchronized BoxCas.Conflict(null)
        if (current.nonce != expectedVersion) {
            return@synchronized BoxCas.Conflict(current.nonce)
        }
        val next = Slot(bytes.copyOf(), current.version + 1, newNonceLocked())
        slots[id] = next
        BoxCas.Ok(next.nonce)
    }

    override fun createFolder(name: String): String = synchronized(lock) {
        val id = newIdLocked()
        folders.add(id)
        id
    }

    override fun createFile(parentId: String, name: String, bytes: ByteArray): String = synchronized(lock) {
        val id = newIdLocked()
        slots[id] = Slot(bytes.copyOf(), 1, newNonceLocked())
        id
    }

    override fun setAnyoneReader(id: String) {
        synchronized(lock) { anyoneReader.add(id) }
    }

    override fun share(fileId: String, email: String): String = synchronized(lock) {
        val permissionId = "perm" + (++permissionCounter)
        permissions.getOrPut(fileId) { mutableListOf() }.add(permissionId to email)
        permissionId
    }

    override fun listPermissions(fileId: String): List<Pair<String, String>> = synchronized(lock) {
        permissions[fileId]?.toList() ?: emptyList()
    }

    override fun removePermission(fileId: String, permissionId: String) {
        synchronized(lock) { permissions[fileId]?.removeAll { it.first == permissionId } }
    }

    override fun quota(): Quota = synchronized(lock) {
        Quota(1000L, slots.values.sumOf { it.bytes.size.toLong() })
    }

    override fun serverTimeMillis(): Long = System.currentTimeMillis()

    override fun trash(id: String) {
        synchronized(lock) {
            slots.remove(id)
            folders.remove(id)
            anyoneReader.remove(id)
            permissions.remove(id)
        }
    }

    /**
     * Creates a fresh world share in this fake: a folder, an empty `dir` file, [pool] empty boxes and
     * an index file. Returns the [BoxIndex] pointing at them.
     */
    fun newWorld(pool: Int = 128): BoxIndex {
        val folder = createFolder("PermaLAN boxes")
        val dir = createFile(folder, "dir", """{"v":1,"files":{}}""".toByteArray(Charsets.UTF_8))
        val boxes = (0 until pool).map { createFile(folder, "box-$it", ByteArray(0)) }
        val index = BoxIndex(1, folder, dir, boxes)
        createFile(folder, "index", BoxIndex.toJson(index).toByteArray(Charsets.UTF_8))
        return index
    }
}
