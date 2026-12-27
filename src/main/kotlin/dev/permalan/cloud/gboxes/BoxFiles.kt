// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import java.nio.file.Path

/** Metadata of one Drive file (a "box"): its version is Drive's `version` field. */
data class BoxMeta(val id: String, val version: String, val size: Long, val nonce: String?) {
    /**
     * CAS token for this content. Drive bumps `version` again a few seconds after a write (seen live:
     * +1 within 1-4 s), so a version-based CAS reports false conflicts. The per-write nonce is stable.
     */
    val token: String get() = nonce ?: "v:$version"
}

/** Outcome of a compare-and-set write by file id. [Conflict.currentVersion] is null when the file is absent. */
sealed class BoxCas {
    data class Ok(val version: String) : BoxCas()
    data class Conflict(val currentVersion: String?) : BoxCas()
}

/** Id-level access to Drive files (no paths). All methods throw IOException on failure. */
interface BoxFiles {
    fun meta(id: String): BoxMeta?                       // null on 404
    fun read(id: String): Pair<ByteArray, String>?       // content + version; null on 404
    fun readRange(id: String, offset: Long, length: Int): ByteArray
    fun download(id: String, target: Path)
    fun overwrite(id: String, bytes: ByteArray): String  // unconditional; returns new version
    fun overwriteFile(id: String, file: Path, progress: (Long) -> Unit = {}): String
    fun casById(id: String, bytes: ByteArray, expectedVersion: String): BoxCas
    fun createFolder(name: String): String
    fun createFile(parentId: String, name: String, bytes: ByteArray): String
    fun setAnyoneReader(id: String)
    fun share(fileId: String, email: String): String     // writer, sendNotificationEmail=false; returns permission id
    fun listPermissions(fileId: String): List<Pair<String, String>>  // (permissionId, emailAddress) for type=user
    fun removePermission(fileId: String, permissionId: String)
    fun quota(): dev.permalan.cloud.Quota
    fun serverTimeMillis(): Long
    fun trash(id: String)                                // DELETE files/{id}; ignore 404
}
