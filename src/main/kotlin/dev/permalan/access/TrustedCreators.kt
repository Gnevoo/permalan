// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path

/**
 * What this PC knows about the creators of its worlds: the key seen first (or received in the invite) and the last
 * permissions signed with it. Another key, or an older revision, is somebody rewriting the world's cloud: the last
 * good permissions stay.
 */
internal class TrustedCreators(private val file: Path) {
    /** Fields are nullable because Gson fills them from a file. [permissions] is the signed file, as text. */
    private class Entry(val key: String? = null, val permissions: String? = null)
    private class Content(val worlds: Map<String, Entry>? = null)

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val entries: LinkedHashMap<String, Entry> by lazy { LinkedHashMap(load()) }
    private val decoded = HashMap<String, WorldPermissions?>()

    @Synchronized
    fun key(cloudId: String): String? = entries[cloudId]?.key

    @Synchronized
    fun current(cloudId: String): WorldPermissions? = decoded.getOrPut(cloudId) {
        val entry = entries[cloudId] ?: return@getOrPut null
        entry.permissions?.let { PermissionsFile.decode(it.toByteArray(Charsets.UTF_8), cloudId) }?.takeIf { it.creator.key == entry.key }
    }

    /** Takes the world's file as it is in the cloud ([bytes], null when there is none) and says which permissions hold. */
    @Synchronized
    fun accept(cloudId: String, bytes: ByteArray?): WorldPermissions? {
        val known = current(cloudId)
        val found = bytes?.let { PermissionsFile.decode(it, cloudId) }
        val key = key(cloudId)
        val problem = when {
            bytes == null -> if (known != null) "is missing" else null
            found == null -> "is damaged or its signature is wrong"
            key != null && key != found.creator.key -> "is signed by somebody who is not the creator"
            known != null && found.revision < known.revision -> "is an old copy (revision ${found.revision}, seen ${known.revision})"
            else -> null
        }
        if (problem != null) PermaLan.LOG.warn("The permissions file of world {} {}; not using it", cloudId, problem)
        if (problem != null || found == null) return known
        if (found != known) {
            entries[cloudId] = Entry(found.creator.key, String(bytes, Charsets.UTF_8))
            decoded[cloudId] = found
            save()
        }
        return found
    }

    /** The creator's key that came in an invite; what this PC already knows wins. */
    @Synchronized
    fun learnKey(cloudId: String, key: String) {
        if (entries[cloudId]?.key != null) return
        entries[cloudId] = Entry(key)
        decoded.remove(cloudId)
        save()
    }

    /** Forgets the world's creator, so the next file in the cloud is believed whoever signed it. */
    @Synchronized
    fun forget(cloudId: String) {
        decoded.remove(cloudId)
        if (entries.remove(cloudId) != null) save()
    }

    private fun load(): Map<String, Entry> = try {
        if (!Files.exists(file)) emptyMap() else
            gson.fromJson(String(Files.readAllBytes(file), Charsets.UTF_8), Content::class.java)?.worlds.orEmpty()
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to read {}", file, e)
        emptyMap()
    }

    private fun save() = try {
        AtomicFiles.writeAtomic(file, gson.toJson(Content(entries)))
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to write {}", file, e)
    }
}
