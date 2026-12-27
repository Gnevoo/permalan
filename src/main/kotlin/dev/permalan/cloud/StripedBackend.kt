// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.permalan.PermaLan
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A world's storage spread over several clouds to add their free space.
 *
 * Everything except packs lives in the [main] cloud exactly as before: head, lease, manifests,
 * settings, icon, skins, signaling. Packs (`worlds/<cloudId>/packs/…`, immutable and named by
 * content) may live in the main cloud or in any volume listed in `volumes.json`:
 * - a new pack goes to the cloud with the most free space;
 * - a pack is found through a cached listing of every cloud's packs folder, refreshed when a pack
 *   is missing (it may have been uploaded by another host, maybe to a volume added since);
 * - listing the packs folder merges every cloud, deleting a pack deletes it where it lives.
 *
 * The manifest format does not change. A world without `volumes.json` behaves exactly as before;
 * the file is read lazily, the first time a pack is touched.
 */
class StripedBackend(
    initialMain: StorageBackend,
    private val cloudId: String,
    private val openVolume: (VolumeSpec) -> StorageBackend,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Told when the world turns out to have moved to another main cloud (to update local bindings). */
    private val onMoved: (MovedTo) -> Unit = {},
) : StorageBackend {

    @Volatile
    private var mainRef: StorageBackend = initialMain

    @Volatile
    private var redirectChecked = false
    private val redirectLock = Any()

    /** Label of the cloud the world was last followed or moved to, or null if it never moved. */
    @Volatile
    var movedLabel: String? = null
        private set

    /**
     * The world's main cloud. The first call follows `moved.json` (at most [MAX_REDIRECTS] hops),
     * so a world moved to another cloud is still found from an old invite or binding.
     */
    private val main: StorageBackend
        get() {
            if (!redirectChecked) followRedirects()
            return mainRef
        }

    private fun followRedirects() {
        synchronized(redirectLock) {
            if (redirectChecked) return
            repeat(MAX_REDIRECTS) {
                val moved = MovedTo.read(mainRef, cloudId) ?: run {
                    redirectChecked = true
                    return
                }
                PermaLan.LOG.info("World {} was moved to {}; following it", cloudId, moved.label)
                movedLabel = moved.label
                mainRef = openVolume(VolumeSpec("moved", moved.provider, moved.appKey, moved.refreshToken, moved.label))
                onMoved(moved)
            }
            // Too many hops: stop at the last cloud reached rather than loop.
            PermaLan.LOG.warn("World {} has more than {} moved.json hops; using the last one", cloudId, MAX_REDIRECTS)
            redirectChecked = true
        }
    }

    /**
     * Switches the main cloud to [newMain] right after this world was copied there. Must run before
     * anything holds an etag from the old cloud (lease, head): the host does it before its session starts.
     */
    fun redirectTo(newMain: StorageBackend, label: String? = null) {
        synchronized(redirectLock) {
            mainRef = newMain
            if (label != null) movedLabel = label
            redirectChecked = true
        }
        reload()
    }

    /**
     * Reads `moved.json` again on the current main cloud: another client may have moved the world
     * since this game session first opened it (instances live for the whole game session). Call it
     * before taking the lease or showing the world's status, never while a session holds etags.
     * Returns true when the main cloud changed.
     */
    fun recheckRedirect(): Boolean {
        val before = synchronized(redirectLock) {
            redirectChecked = false
            mainRef
        }
        followRedirects()
        val changed = mainRef !== before
        if (changed) reload()
        return changed
    }

    /** True when the current main cloud holds `moved.json`: nobody may host or write there any more. */
    fun isMovedAway(): Boolean = MovedTo.read(mainRef, cloudId) != null

    /** The current main cloud itself, without the pack spreading (for moving the world). */
    fun mainBackend(): StorageBackend = main

    private class Member(
        val id: String,
        val label: String,
        val backend: StorageBackend,
        val isMain: Boolean,
        val draining: Boolean = false,
    ) {
        @Volatile var quota: Quota? = null
        @Volatile var quotaAtMillis: Long = 0L
        /** Bytes uploaded or being uploaded since [quota] was read. */
        val pendingBytes = AtomicLong()
        override fun toString(): String = "Member(id=$id, label=$label)"
    }

    private val packsPrefix = "worlds/$cloudId/packs/"
    private val loadLock = Any()

    @Volatile
    private var loaded: List<Member>? = null

    @Volatile
    private var lastRefreshMillis = 0L

    @Volatile
    private var lastReloadMillis = 0L

    /** Pack path -> the cloud that holds it. */
    private val location = ConcurrentHashMap<String, Member>()

    private fun members(): List<Member> {
        loaded?.let { return it }
        synchronized(loadLock) {
            loaded?.let { return it }
            val spec = WorldVolumes.load(main, cloudId)?.let { WorldVolumes.parse(it.bytes) }
            val list = buildList {
                add(Member(MAIN_ID, "main", main, isMain = true))
                spec?.volumes?.forEach { add(Member(it.id, it.label, openVolume(it), isMain = false, draining = it.draining)) }
            }
            if (list.size > 1) PermaLan.LOG.info("World {} spreads its packs over {} clouds", cloudId, list.size)
            loaded = list
            lastReloadMillis = clock()
            return list
        }
    }

    /** Forgets the volume list and pack locations; the next pack access reads `volumes.json` again. */
    fun reload() {
        synchronized(loadLock) {
            loaded = null
            location.clear()
        }
    }

    /** True when the world uses at least one cloud besides the main one. */
    fun hasVolumes(): Boolean = members().size > 1

    /** Follows `moved.json` and reads `volumes.json` ahead of time, so a join does not wait for them later. */
    fun preload() {
        members()
    }

    private fun isPack(path: String): Boolean = path.startsWith(packsPrefix)

    private fun overlapsPacks(prefix: String): Boolean = packsPrefix.startsWith(prefix) || prefix.startsWith(packsPrefix)

    // ------------------------------------------------------------------ routing

    override val id: String get() = main.id

    override fun readSmall(path: String): Versioned? = ownerOf(path).readSmall(path)

    override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult =
        main.writeIfMatch(path, bytes, expectedEtag)

    override fun upload(path: String, file: Path, progress: (Long) -> Unit) {
        val members = members()
        if (!isPack(path) || members.size == 1) {
            main.upload(path, file, progress)
            return
        }
        val size = Files.size(file)
        val target = pickTarget(members, size)
        target.pendingBytes.addAndGet(size)
        var uploaded = false
        try {
            target.backend.upload(path, file, progress)
            uploaded = true
            location[path] = target
        } finally {
            // A failed upload frees its reservation; a successful one stays counted as used
            // until the next quota read.
            if (!uploaded) target.pendingBytes.addAndGet(-size)
        }
    }

    override fun readRange(path: String, offset: Long, length: Int): ByteArray =
        ownerOf(path).readRange(path, offset, length)

    override fun download(path: String, target: Path) {
        ownerOf(path).download(path, target)
    }

    override fun download(path: String, target: Path, onBytes: (Long) -> Unit) {
        ownerOf(path).download(path, target, onBytes)
    }

    override fun list(prefix: String): List<RemoteFile> = listMerged(prefix) { it.list(prefix) }

    override fun listQuick(prefix: String): List<RemoteFile> = listMerged(prefix) { it.listQuick(prefix) }

    override fun delete(path: String) {
        if (!isPack(path)) {
            main.delete(path)
            return
        }
        val members = members()
        val owner = location.remove(path)
        if (owner != null || members.size == 1) {
            (owner?.backend ?: main).delete(path)
        } else {
            // Unknown location: it is absent or somewhere we have not listed. Deleting an absent
            // file is not an error, so try every cloud.
            for (m in members) m.backend.delete(path)
        }
    }

    override fun quota(): Quota {
        var total = 0L
        var used = 0L
        for (m in members()) {
            val q = m.backend.quota()
            m.quota = q
            m.quotaAtMillis = clock()
            m.pendingBytes.set(0)
            total += q.totalBytes
            used += q.usedBytes
        }
        return Quota(total, used)
    }

    override fun serverTimeMillis(): Long = main.serverTimeMillis()

    override val maxBlobBytes: Long get() = members().minOf { it.backend.maxBlobBytes }

    override val uploadParallelism: Int get() = members().minOf { it.backend.uploadParallelism }

    override val downloadParallelism: Int get() = members().minOf { it.backend.downloadParallelism }

    override val readsParts: Boolean get() = members().all { it.backend.readsParts }

    // ------------------------------------------------------------------ managing volumes

    /** One cloud of the world and its space, for the settings screen. */
    data class CloudUsage(val id: String, val label: String, val isMain: Boolean, val draining: Boolean, val quota: Quota?)

    /** Every cloud of the world with a fresh quota (null when it could not be read). */
    fun usage(): List<CloudUsage> = members().map { m ->
        val q = try {
            m.backend.quota().also {
                m.quota = it
                m.quotaAtMillis = clock()
                m.pendingBytes.set(0)
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read the free space of cloud {}: {}", m.label, e.message)
            null
        }
        CloudUsage(m.id, m.label, m.isMain, m.draining, q)
    }

    /**
     * Adds [spec] as a volume. Reads its quota first, so a cloud that does not answer is never
     * added. Throws IllegalArgumentException when a volume with the same id is already there.
     */
    fun addVolume(spec: VolumeSpec) {
        val volume = openVolume(spec)
        volume.quota()
        // A cloud that already holds this world (its old main cloud after a move, or a copy) must not
        // become a volume: its packs would be taken as the volume's and moved away when it is removed.
        if (MovedTo.read(volume, cloudId) != null || volume.listQuick(packsPrefix).isNotEmpty()) {
            throw CloudHoldsWorldException()
        }
        updateVolumes { current ->
            require(current.volumes.none { it.id == spec.id }) { "This cloud is already part of the world" }
            current.copy(volumes = current.volumes + spec.copy(draining = false))
        }
    }

    /**
     * Removes volume [volumeId] without losing data: marks it draining (no new packs go there),
     * moves each of its packs to the other clouds, then drops it from the list. If a move fails
     * (for example no space elsewhere) the volume is put back in use and the error is rethrown;
     * packs already moved simply stay where they went.
     */
    fun removeVolume(volumeId: String, progress: (done: Int, total: Int) -> Unit = { _, _ -> }) {
        updateVolumes { current ->
            require(current.volumes.any { it.id == volumeId }) { "This cloud is not part of the world" }
            current.copy(volumes = current.volumes.map { if (it.id == volumeId) it.copy(draining = true) else it })
        }
        try {
            drain(volumeId, progress)
        } catch (e: Exception) {
            runCatching {
                updateVolumes { current ->
                    current.copy(volumes = current.volumes.map { if (it.id == volumeId) it.copy(draining = false) else it })
                }
            }
            throw e
        }
        updateVolumes { current -> current.copy(volumes = current.volumes.filterNot { it.id == volumeId }) }
        PermaLan.LOG.info("World {}: cloud {} removed, its packs are in the other clouds", cloudId, volumeId)
    }

    private fun drain(volumeId: String, progress: (done: Int, total: Int) -> Unit) {
        val members = members()
        val source = members.first { it.id == volumeId }
        val packs = source.backend.list(packsPrefix).filter { isPack(it.path) }
        PermaLan.LOG.info("World {}: moving {} packs off {} before removing it", cloudId, packs.size, source.label)
        progress(0, packs.size)
        for ((index, pack) in packs.withIndex()) {
            val tmp = Files.createTempFile("permalan-move-", ".pack")
            try {
                source.backend.download(pack.path, tmp)
                val got = Files.size(tmp)
                if (got != pack.size) throw IOException("Moving a pack: got $got bytes, expected ${pack.size}")
                val target = pickTarget(members.filter { it !== source }, got)
                target.pendingBytes.addAndGet(got)
                target.backend.upload(pack.path, tmp) {}
                // Only delete the original once the copy reads back to its last byte.
                if (got > 0) {
                    val last = target.backend.readRange(pack.path, got - 1, 1)
                    val expected = java.io.RandomAccessFile(tmp.toFile(), "r").use { it.seek(got - 1); it.readByte() }
                    if (last.size != 1 || last[0] != expected) throw IOException("Moving a pack: the copy could not be verified")
                }
                location[pack.path] = target
                source.backend.delete(pack.path)
            } finally {
                Files.deleteIfExists(tmp)
            }
            progress(index + 1, packs.size)
        }
    }

    /** Read-modify-write of `volumes.json` with CAS, retried on conflict; reloads the list after. */
    private fun updateVolumes(transform: (WorldVolumes) -> WorldVolumes) {
        val path = WorldVolumes.path(cloudId)
        repeat(CAS_ATTEMPTS) {
            val current = main.readSmall(path)
            val parsed = current?.let { WorldVolumes.parse(it.bytes) } ?: WorldVolumes()
            val next = transform(parsed)
            when (main.writeIfMatch(path, WorldVolumes.encode(next), current?.etag)) {
                is CasResult.Ok -> {
                    reload()
                    return
                }
                is CasResult.Conflict -> Unit
            }
        }
        throw IOException("volumes.json kept changing; try again")
    }

    // ------------------------------------------------------------------ helpers

    private fun listMerged(prefix: String, listing: (StorageBackend) -> List<RemoteFile>): List<RemoteFile> {
        val members = members()
        if (members.size == 1 || !overlapsPacks(prefix)) return listing(main)
        val byPath = LinkedHashMap<String, RemoteFile>()
        for ((member, files) in listEach(members, listing)) {
            for (f in files) {
                // Volumes only ever hold packs; anything else there is not part of the world.
                if (!member.isMain && !isPack(f.path)) continue
                if (isPack(f.path)) location.putIfAbsent(f.path, member)
                byPath.putIfAbsent(f.path, f)
            }
        }
        return byPath.values.toList()
    }

    /** Lists every cloud at the same time; one failing cloud fails the whole listing. */
    private fun listEach(
        members: List<Member>,
        listing: (StorageBackend) -> List<RemoteFile>,
    ): List<Pair<Member, List<RemoteFile>>> {
        val futures = members.map { m ->
            java.util.concurrent.CompletableFuture.supplyAsync { m to listing(m.backend) }
        }
        return futures.map { f ->
            try {
                f.join()
            } catch (e: java.util.concurrent.CompletionException) {
                val cause = e.cause
                if (cause is IOException) throw cause
                throw IOException("Listing a world cloud failed: ${cause?.javaClass?.simpleName}", cause)
            }
        }
    }

    /** The backend holding [path]: the main cloud for everything but packs. */
    private fun ownerOf(path: String): StorageBackend {
        if (!isPack(path)) return main
        if (members().size == 1) return main
        location[path]?.let { return it.backend }
        refreshLocations()
        location[path]?.let { return it.backend }
        // Not found anywhere we know: maybe another host added a volume since we read the list.
        if (clock() - lastReloadMillis >= RELOAD_MIN_INTERVAL_MILLIS) {
            reload()
            refreshLocations(force = true)
            location[path]?.let { return it.backend }
        }
        // Let the main cloud report the file as missing, as it did before volumes existed.
        return main
    }

    private fun refreshLocations(force: Boolean = false) {
        val now = clock()
        if (!force && now - lastRefreshMillis < REFRESH_MIN_INTERVAL_MILLIS) return
        lastRefreshMillis = now
        list(packsPrefix)
    }

    /** The cloud with the most free space after its safety margin. */
    private fun pickTarget(members: List<Member>, size: Long): Member {
        var best: Member? = null
        var bestFree = Long.MIN_VALUE
        for (m in members) {
            if (m.draining) continue
            val q = cachedQuota(m) ?: continue
            val free = q.totalBytes - q.usedBytes - m.pendingBytes.get() - margin(m, q)
            if (free > bestFree) {
                best = m
                bestFree = free
            }
        }
        val target = best ?: members[0]
        if (bestFree < size) {
            PermaLan.LOG.warn(
                "No cloud of world {} has room for a {}-byte pack; trying {} anyway",
                cloudId,
                size,
                target.label,
            )
        }
        return target
    }

    private fun cachedQuota(m: Member): Quota? {
        val now = clock()
        val current = m.quota
        if (current != null && now - m.quotaAtMillis < QUOTA_TTL_MILLIS) return current
        return try {
            val fresh = m.backend.quota()
            m.quota = fresh
            m.quotaAtMillis = now
            m.pendingBytes.set(0)
            fresh
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read the free space of cloud {}: {}", m.label, e.message)
            current
        }
    }

    /** Space kept free: more on the main cloud, which also stores manifests, settings and skins. */
    private fun margin(m: Member, q: Quota): Long =
        if (m.isMain) maxOf(MAIN_MARGIN_BYTES, q.totalBytes / 20) else maxOf(VOLUME_MARGIN_BYTES, q.totalBytes / 50)

    companion object {
        const val MAIN_ID = "main"
        private const val MAIN_MARGIN_BYTES = 64L shl 20
        private const val VOLUME_MARGIN_BYTES = 16L shl 20
        private const val QUOTA_TTL_MILLIS = 5 * 60_000L
        private const val REFRESH_MIN_INTERVAL_MILLIS = 10_000L
        private const val RELOAD_MIN_INTERVAL_MILLIS = 60_000L
        private const val CAS_ATTEMPTS = 5
        private const val MAX_REDIRECTS = 3
    }
}

/** The cloud picked as an extra volume already holds a copy of this world. */
class CloudHoldsWorldException : IOException("This cloud already holds a copy of this world")
