// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.hopline.p2p.SignalStore

/** The world's cloud storage as Hopline's extra P2P signaling channel (paths and format unchanged). */
class StorageSignalStore(private val backend: StorageBackend) : SignalStore {
    override val id: String get() = backend.id
    override fun serverTimeMillis(): Long = backend.serverTimeMillis()
    override fun listQuick(prefix: String): List<SignalStore.Entry> =
        backend.listQuick(prefix).map { SignalStore.Entry(it.path, it.etag) }
    override fun readSmall(path: String): SignalStore.Blob? =
        backend.readSmall(path)?.let { SignalStore.Blob(it.bytes, it.etag) }
    override fun createIfAbsent(path: String, bytes: ByteArray): Boolean =
        backend.writeIfMatch(path, bytes, null) !is CasResult.Conflict
    override fun delete(path: String) = backend.delete(path)
}
