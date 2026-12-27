// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.client.ExitSync
import dev.permalan.client.shortReason
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import dev.permalan.mods.ModCheck
import dev.permalan.sync.FileStamps
import dev.permalan.sync.LocalPackStore
import dev.permalan.sync.Manifest
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.PackCache
import dev.permalan.sync.PackCompactor
import dev.permalan.sync.PackWriter
import dev.permalan.sync.SnapshotBuilder
import dev.permalan.sync.SnapshotResult
import dev.permalan.sync.SlowDiskException
import dev.permalan.sync.SnapshotStats
import dev.permalan.util.AtomicFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

sealed class HostEvent {
    object SyncStarted : HostEvent()
    data class Progress(val doneBytes: Long, val totalBytes: Long) : HostEvent()
    data class Uploaded(val generation: Long, val chunksChanged: Int, val bytes: Long, val millis: Long) : HostEvent()
    object NothingChanged : HostEvent()
    data class HeldByOther(val holderName: String) : HostEvent()
    object Deleted : HostEvent()                // the cloud copy of this world has been deleted
    object RemoteIsNewer : HostEvent()          // cloud head differs from the last head this machine uploaded
    data class ModsMismatch(val diff: ModDiff) : HostEvent()
    object LeaseLost : HostEvent()
    data class Error(val message: String) : HostEvent()
    /** Sent once per session, the first time the disk turns out to be slow: uploads now wait [intervalMinutes]. */
    data class SlowDisk(val intervalMinutes: Long) : HostEvent()
    /** A sync that started was dropped without uploading (the server is stopping); not a failure. */
    data class Skipped(val reason: String) : HostEvent()
}

/** Thrown by `prepareStaging` when this sync must not copy the world now (the server is stopping). */
class SyncSkippedException(message: String) : Exception(message)

class HostSession(
    private val backend: StorageBackend,
    private val cloudId: String,
    private val self: Holder,
    private val modsHash: String,
    private val mcVersion: String,
    private val cacheDir: Path,                      // local per-world cache: state.json, staging/, packs/
    private val prepareStaging: (staging: Path, freshSave: Boolean) -> Unit,   // caller makes `staging` a consistent copy of the world (blocking)
    private val events: (HostEvent) -> Unit,         // called from worker threads
    private val uploadIntervalMillis: Long = 5 * 60_000,
    private val heartbeatIntervalMillis: Long = 30_000,
    leaseClock: (() -> Long)? = null,                // tests; default backend.serverTimeMillis
    private val maxBackups: Int = 3,
    private val minBackups: Int = 2,
    private val modList: List<String> = emptyList(),
) {
    private val root = "worlds/$cloudId"
    private val leasePath = "$root/lease.json"
    private val stateFile = cacheDir.resolve("state.json")
    private val stampsFile = cacheDir.resolve("stamps.json")
    private val stagingDir = cacheDir.resolve("staging")
    private val packsDir = cacheDir.resolve("packs")
    private val outgoingDir = cacheDir.resolve("outgoing")

    private val clock: () -> Long = leaseClock ?: { backend.serverTimeMillis() }
    private val lease = LeaseManager(backend, leasePath, self, clock = clock)

    private val syncLock = ReentrantLock()
    // Guarded by syncLock. Remote pack path -> content of the packs the cloud already holds from an
    // attempt of [uploadedGeneration] that uploaded and verified them but did not finish the commit.
    private val uploadedPacks = HashMap<String, String>()

    /** In the names of this session's packs: a host that comes back after another one has taken over writes no pack of that one. */
    private val packTag = "-" + java.lang.Long.toString(java.security.SecureRandom().nextLong() and 0xFFFFFFFFL, 36)
    private var uploadedGeneration: Long? = null
    private val stopLock = Any()
    private val leaseLostEmitted = AtomicBoolean(false)
    private val transports = AtomicReference<List<Transport>>(emptyList())

    fun updateTransports(list: List<Transport>) {
        val snapshot = list.toList()
        val prev = transports.getAndSet(snapshot)
        if (prev != snapshot && active) {
            synchronized(stopLock) {
                if (active) {
                    try {
                        executor?.submit { runHeartbeat() }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    private var previous: Manifest? = null

    /** The files as they were in [previous], if it was made here. */
    private var stamps: FileStamps? = null

    @Volatile
    private var lastUploadStartMillis: Long = 0L

    @Volatile
    private var consecutiveSyncFailures: Int = 0

    // 1.3.2: each slow-disk finding doubles the automatic upload interval (at most [MAX_SLOW_DISK_LEVEL]
    // times); [FAST_SYNCS_TO_RECOVER] fast copies in a row undo one step.
    @Volatile
    private var slowDiskLevel: Int = 0
    private var fastSyncsInARow: Int = 0
    private val slowDiskNoticeSent = AtomicBoolean(false)

    // Set when the server starts stopping: only the final upload may run from then on.
    @Volatile
    private var periodicPaused: Boolean = false

    private var executor: ScheduledExecutorService? = null
    private var gcExecutor: ExecutorService? = null
    private var heartbeatFuture: ScheduledFuture<*>? = null
    private var uploadFuture: ScheduledFuture<*>? = null

    fun start(): Boolean {
        if (active) return true

        val state = loadState()
        val acquiredLease = acquireLease() ?: return false

        val head = acquiredLease.head
        if (!headMatchesLastUpload(head, state)) return false

        if (modList.isNotEmpty() && !checkAndPublishModList()) return false

        if (!loadPreviousManifest(head)) return false
        committedHead = head
        stamps = loadStamps(head)

        leaseLostEmitted.set(false)
        active = true

        startSchedulers()
        return true
    }

    /** Takes the lease, retrying once after a lost race. Reports why and returns null when it is not ours. */
    private fun acquireLease(): Lease? {
        var acq = lease.tryAcquire(transports.get(), modsHash, mcVersion)
        if (acq is AcquireResult.LostRace) {
            acq = lease.tryAcquire(transports.get(), modsHash, mcVersion)
        }

        return when (acq) {
            is AcquireResult.Acquired -> acq.lease
            is AcquireResult.HeldBy -> {
                events(HostEvent.HeldByOther(acq.lease.holder?.name ?: "?"))
                null
            }
            is AcquireResult.LostRace -> {
                events(HostEvent.Error("Failed to acquire lease (lost race)"))
                null
            }
        }
    }

    /** False (lease released, RemoteIsNewer reported) when the cloud head is not the last one this machine uploaded. */
    private fun headMatchesLastUpload(head: String?, state: LocalState): Boolean {
        if (head != null && head != state.lastHead) {
            events(if (dev.permalan.world.StopPermanence.isDeleted(head)) HostEvent.Deleted else HostEvent.RemoteIsNewer)
            try {
                lease.release()
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to release lease after RemoteIsNewer: {}", e.message)
            }
            return false
        }
        return true
    }

    /** Compares the cloud mods.json with ours and writes ours. False (lease released) when hosting must stop. */
    private fun checkAndPublishModList(): Boolean {
        val modsPath = "$root/mods.json"
        val localNested = PermaLan.nestedModIds()
        val nestedToWrite = localNested.filter { id -> modList.any { it.substringBefore('@') == id } }.toSet()
        val blocked = try {
            val ignoredRead = java.util.concurrent.CompletableFuture.supplyAsync { ModCheck.ignoredByWorld(backend, cloudId) }
            val existing = backend.readSmall(modsPath)
            val ignored = ignoredRead.join()
            var blocking = false
            if (existing != null) {
                val cloudMods = ModList.fromJson(existing.bytes)
                // The same filter as the check before opening: never stop here for something it let through.
                val hidden = ModList.nestedFromJson(existing.bytes) + ModList.clientFromJson(existing.bytes) +
                    PermaLan.neverComparedModIds() + ignored
                val diff = ModList.diff(ModCheck.comparable(cloudMods, hidden), ModCheck.comparable(modList, hidden))
                if (diff.blocking) {
                    events(HostEvent.ModsMismatch(diff))
                    active = false
                    try {
                        lease.release()
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Failed to release lease after ModsMismatch: {}", e.message)
                    }
                    blocking = true
                } else if (!diff.isEmpty) {
                    events(HostEvent.ModsMismatch(diff))
                }
            }
            if (!blocking) {
                val res = backend.writeIfMatch(modsPath, ModList.toJson(modList, nestedToWrite, PermaLan.detectedIgnorableModIds(), ignored), existing?.etag)
                if (res is CasResult.Conflict) {
                    PermaLan.LOG.warn("Conflict writing {} for {}: {}", modsPath, cloudId, res.currentEtag)
                }
            }
            blocking
        } catch (e: Exception) {
            active = false
            try {
                lease.release()
            } catch (_: Exception) {
            }
            events(HostEvent.Error(e.message ?: e.javaClass.simpleName))
            return false
        }
        if (blocked) return false
        return true
    }

    /** Loads the head manifest into [previous]. False (lease released, error reported) when it cannot be read. */
    private fun loadPreviousManifest(head: String?): Boolean {
        previous = try {
            if (head != null) {
                val versioned = backend.readSmall(head)
                    ?: throw IllegalStateException("Missing head manifest: $head")
                ManifestJson.fromJson(String(versioned.bytes, Charsets.UTF_8))
            } else {
                null
            }
        } catch (e: Exception) {
            try {
                lease.release()
            } catch (_: Exception) {
            }
            events(HostEvent.Error(e.message ?: e.javaClass.simpleName))
            return false
        }
        return true
    }

    /** Creates the host and GC executors and schedules the heartbeat, the first upload and the fallback upload check. */
    private fun startSchedulers() {
        val threadCounter = AtomicInteger(1)
        val exec = Executors.newScheduledThreadPool(2) { r ->
            val n = threadCounter.getAndIncrement()
            Thread(r, if (n == 1) "PermaLAN-Host" else "PermaLAN-Host-$n").apply { isDaemon = true }
        }
        synchronized(stopLock) {
            executor = exec
            if (gcExecutor == null) {
                gcExecutor = Executors.newSingleThreadExecutor { r ->
                    Thread(r, "PermaLAN-GC").apply { isDaemon = true }
                }
            }
            heartbeatFuture = exec.scheduleAtFixedRate(
                { runHeartbeat() },
                heartbeatIntervalMillis,
                heartbeatIntervalMillis,
                TimeUnit.MILLISECONDS,
            )
            if (previous == null) {
                // Never uploaded: others cannot join until the first copy is in the cloud.
                exec.execute {
                    if (active) syncNow(freshSave = false)
                }
            } else {
                // Already in the cloud and we are at its head. Loading the world rewrites level.dat,
                // player data and the spawn chunks (a few MB) but nothing the cloud copy is missing,
                // so the first upload waits for the normal interval instead of starting on entry.
                lastUploadStartMillis = System.currentTimeMillis()
            }
            uploadFuture = exec.scheduleWithFixedDelay(
                {
                    if (active && !periodicPaused) {
                        val last = lastUploadStartMillis
                        if (last > 0L && System.currentTimeMillis() - last >= effectiveUploadIntervalMillis() + FALLBACK_EXTRA_MILLIS) {
                            syncIfIdle(freshSave = false)
                        }
                    }
                },
                FALLBACK_CHECK_INTERVAL_MILLIS,
                FALLBACK_CHECK_INTERVAL_MILLIS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    fun currentGeneration(): Long? = previous?.generation

    /**
     * Delay before the next automatic upload: the normal interval, doubled per consecutive failure
     * from the second on and once more per slow-disk step (1.3.2), at most 60 min.
     */
    internal fun effectiveUploadIntervalMillis(): Long {
        val n = consecutiveSyncFailures
        val failureSteps = if (n <= 1) 0 else minOf(n - 1, 4)   // 2, 4, 8, 16
        val steps = minOf(failureSteps + slowDiskLevel, 4)
        if (steps == 0) return uploadIntervalMillis
        return minOf(uploadIntervalMillis * (1L shl steps), MAX_BACKOFF_INTERVAL_MILLIS)
    }

    internal fun setConsecutiveSyncFailuresForTest(n: Int) {
        consecutiveSyncFailures = n
    }

    internal fun slowDiskLevelForTest(): Int = slowDiskLevel

    /**
     * Called when the server starts stopping: no automatic upload may start from now on (they raced
     * the slow shutdown save in the Xtroz98 log and uploaded half-written chunks). The final upload
     * after the server stopped ([stopAsync]) still runs.
     */
    fun pausePeriodicUploads() {
        // Called on the Server thread: no lock (stopLock can be held across a lease write). The
        // fallback timer and onWorldSaved check the flag; stopAsync cancels the timer itself.
        periodicPaused = true
    }

    /**
     * An automatic or manual upload that never queues: if another sync (or the cloud cleanup) holds
     * the sync lock, this one is skipped and returns null; the fallback timer tries again later.
     */
    fun syncIfIdle(freshSave: Boolean = false): HostEvent? {
        if (periodicPaused) return null
        if (!syncLock.tryLock()) {
            PermaLan.LOG.info("Upload skipped: the previous one is still running")
            return null
        }
        try {
            return syncNowAttempt(freshSave, true, 0)
        } finally {
            syncLock.unlock()
        }
    }

    /** Copy time feedback (1.3.2): a slow copy lengthens the interval, a run of fast ones shortens it again. */
    private fun recordPrepareMillis(millis: Long) {
        if (millis >= SLOW_PREPARE_MILLIS) {
            fastSyncsInARow = 0
            noteSlowDisk("saving and copying the world took ${millis / 1000} s")
        } else if (millis < SLOW_PREPARE_MILLIS / 4 && slowDiskLevel > 0) {
            if (++fastSyncsInARow >= FAST_SYNCS_TO_RECOVER) {
                fastSyncsInARow = 0
                slowDiskLevel--
                PermaLan.LOG.info(
                    "The disk keeps up again; automatic uploads every {} min",
                    effectiveUploadIntervalMillis() / 60_000L,
                )
            }
        } else {
            fastSyncsInARow = 0
        }
    }

    private fun noteSlowDisk(reason: String) {
        if (slowDiskLevel < MAX_SLOW_DISK_LEVEL) slowDiskLevel++
        val minutes = effectiveUploadIntervalMillis() / 60_000L
        PermaLan.LOG.warn("Slow disk: {}; automatic uploads now every {} min", reason, minutes)
        if (slowDiskNoticeSent.compareAndSet(false, true)) {
            events(HostEvent.SlowDisk(minutes))
        }
    }

    fun nextSyncInMillis(): Long? {
        if (!active) return null
        val last = lastUploadStartMillis
        if (last <= 0L) return null
        return (last + effectiveUploadIntervalMillis() - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    fun onWorldSaved() {
        if (!active || periodicPaused) return
        val last = lastUploadStartMillis
        if (last <= 0L || System.currentTimeMillis() - last < effectiveUploadIntervalMillis()) return
        synchronized(stopLock) {
            if (!active) return
            try {
                executor?.submit {
                    if (active && System.currentTimeMillis() - lastUploadStartMillis >= effectiveUploadIntervalMillis()) {
                        syncIfIdle(freshSave = true)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun syncNow(freshSave: Boolean = false, runGc: Boolean = true): HostEvent = syncNowAttempt(freshSave, runGc, 0)

    /**
     * Next free generation. A manifest can exist above the head when an earlier upload wrote it but
     * could not commit the head (lease lost, crash): reusing that number would fail forever with
     * "manifest exists", so skip past every manifest already in the cloud.
     */
    private fun nextGeneration(prev: Manifest?): Long {
        var next = maxOf((prev?.generation ?: 0L) + 1L, minNextGeneration)
        try {
            for (f in backend.list("$root/manifests")) {
                val n = f.path.substringAfterLast('/').removeSuffix(".json").toLongOrNull() ?: continue
                if (n >= next) next = n + 1L
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not list manifests to pick the next generation: {}", e.message)
        }
        return next
    }

    @Volatile
    private var minNextGeneration: Long = 0L

    private fun syncNowAttempt(
        freshSave: Boolean,
        runGc: Boolean,
        attempt: Int,
        closingProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): HostEvent {
        syncLock.withLock {
            if (!active || handingOff) {
                return HostEvent.Error("Session is not active")
            }
            lastUploadStartMillis = System.currentTimeMillis()
            events(HostEvent.SyncStarted)
            val startNanos = System.nanoTime()
            try {
                if (!settleLease()) return HostEvent.Error("Session is not active")
                Files.createDirectories(stagingDir)
                val steps = Steps()
                val prev = previous
                // The cloud can be asked while this computer copies the world.
                val nextGeneration = CompletableFuture.supplyAsync({ nextGeneration(prev) }) { Thread(it, "PermaLAN-NextGeneration").apply { isDaemon = true }.start() }
                val prepareStart = System.nanoTime()
                prepareStaging(stagingDir, freshSave)
                steps.done("copying")
                // The exit copy runs after the server stopped and copies all of it: not a measure of the disk.
                if (closingProgress == null) recordPrepareMillis((System.nanoTime() - prepareStart) / 1_000_000L)

                val generation = nextGeneration.join()
                steps.done("asking the cloud")
                if (uploadedGeneration != generation) {
                    uploadedPacks.clear()
                    uploadedGeneration = null
                }
                val result = buildSnapshot(prev, generation)
                steps.done("reading")
                val stats = result.stats
                if (prev != null && stats.filesChanged == 0 && stats.chunksChanged == 0) {
                    deleteFiles(result.packs)
                    stamps = FileStamps(prev.generation, result.stamps.files).also { committedHead?.let { head -> saveStamps(head, it) } }
                    events(HostEvent.NothingChanged)
                    consecutiveSyncFailures = 0
                    return HostEvent.NothingChanged
                }

                val (finalManifest, allPacks) = compactPacks(result, generation, waiting = closingProgress != null)
                steps.done("tidying")

                val manifestBytes = ManifestJson.toJson(finalManifest).toByteArray(Charsets.UTF_8)
                val packSizes = allPacks.map { Files.size(it) }
                val packBytes = packSizes.sum()
                val totalBytes = packBytes + manifestBytes.size.toLong()

                val progress = UploadProgress(totalBytes, allPacks.size, closingProgress)

                uploadPacks(allPacks, packSizes, progress::reportPackProgress, progress::markPackFinished)
                steps.done("sending")
                verifyUploadedPacks(allPacks, packSizes)
                steps.done("checking")
                uploadedGeneration = generation
                for (i in allPacks.indices) {
                    uploadedPacks["$root/packs/${allPacks[i].fileName}"] = contentOf(allPacks[i])
                }

                val manifestPath = "$root/manifests/$generation.json"
                val conflict = writeManifest(manifestPath, manifestBytes, allPacks, generation, runGc, attempt, closingProgress)
                if (conflict != null) return conflict
                progress.emitFinal()

                if (!lease.commitHead(manifestPath)) {
                    handleLeaseLost()
                    return HostEvent.LeaseLost
                }

                steps.done("closing")

                adoptCommittedHead(manifestPath, finalManifest, allPacks)
                stamps = result.stamps.also { saveStamps(manifestPath, it) }
                val uploaded = reportUploaded(generation, stats, packBytes, startNanos, runGc, finalManifest, steps)
                consecutiveSyncFailures = 0
                return uploaded
            } catch (e: SyncSkippedException) {
                PermaLan.LOG.info("Upload skipped: {}", e.message)
                val skipped = HostEvent.Skipped(e.message ?: "skipped")
                events(skipped)
                return skipped
            } catch (e: Exception) {
                if (periodicPaused && closingProgress == null) {
                    // An automatic upload caught by the shutdown: the final upload takes over.
                    PermaLan.LOG.info("Upload stopped by the shutdown: {}", SyncErrors.describe(e))
                    val skipped = HostEvent.Skipped("the world is being saved for exit")
                    events(skipped)
                    return skipped
                }
                val slow = e as? SlowDiskException ?: e.cause as? SlowDiskException
                if (slow != null) {
                    // Not a cloud failure: wait longer and say why, in plain words.
                    noteSlowDisk(slow.message ?: "slow disk")
                    val minutes = effectiveUploadIntervalMillis() / 60_000L
                    val err = HostEvent.Error("${SyncErrors.describe(slow)}; retrying in $minutes min")
                    PermaLan.LOG.warn("Host sync failed for {}: {}", cloudId, err.message)
                    events(err)
                    return err
                }
                val err = HostEvent.Error(SyncErrors.describe(e))
                PermaLan.LOG.warn("Host sync failed for {}: {}", cloudId, err.message)
                val failures = ++consecutiveSyncFailures
                if (failures >= 2) {
                    PermaLan.LOG.warn(
                        "Uploads failing ({} in a row); next automatic try in {} min",
                        failures,
                        effectiveUploadIntervalMillis() / 60_000L,
                    )
                }
                events(err)
                return err
            }
        }
    }

    /** Empties outgoing/ and writes the new packs of [generation] there from the staging copy. */
    private fun buildSnapshot(prev: Manifest?, generation: Long): SnapshotResult {
        clearDirectory(outgoingDir)

        return SnapshotBuilder(maxPackBytes = backend.maxBlobBytes, oldPacks = packsDir, tag = packTag)
            .build(stagingDir, prev, generation, outgoingDir, known = stamps)
    }

    /**
     * Rewrites the live data of sparse local packs into new packs when the compactor finds any.
     * Returns the manifest to upload and every pack to upload; on failure the snapshot is used as is.
     * While the player is [waiting] to leave it is left for the next copy, unless there is a lot to win.
     */
    private fun compactPacks(result: SnapshotResult, generation: Long, waiting: Boolean): Pair<Manifest, List<Path>> {
        var finalManifest = result.manifest
        val allPacks = ArrayList(result.packs)
        val plan = try {
            PackCompactor.plan(result.manifest, localPackSizes())?.takeIf { !waiting || it.deadBytes > WORTH_WAITING_BYTES }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Pack compaction skipped: {}", e.message ?: e.javaClass.simpleName)
            null
        }
        if (plan != null && plan.packs.isNotEmpty()) {
            var compactionWriter: PackWriter? = null
            try {
                val writer = PackWriter(generation, outgoingDir, backend.maxBlobBytes, firstSeq = 1000, tag = packTag)
                compactionWriter = writer
                val compacted = PackCompactor.apply(result.manifest, plan, LocalPackStore(packsDir), writer)
                val compactionPacks = writer.close()
                compactionWriter = null
                finalManifest = compacted
                allPacks.addAll(compactionPacks)
                PermaLan.LOG.info(
                    "Compacted {} packs: {} MB live rewritten, {} MB dead left for GC",
                    plan.packs.size,
                    plan.liveBytes / (1024.0 * 1024.0),
                    plan.deadBytes / (1024.0 * 1024.0),
                )
            } catch (e: Exception) {
                PermaLan.LOG.warn("Pack compaction skipped: {}", e.message ?: e.javaClass.simpleName)
                try {
                    compactionWriter?.close()
                } catch (_: Exception) {
                }
                deleteCompactionLeftovers(result.packs)
            }
        }
        return finalManifest to allPacks
    }

    private fun deleteCompactionLeftovers(resultPacks: List<Path>) {
        // Remove any compaction packs (renamed to *-1000+.pack) written before the failure.
        val resultNames = resultPacks.map { it.fileName.toString() }.toSet()
        try {
            Files.list(outgoingDir).use { stream ->
                for (p in stream.toList()) {
                    if (p.fileName.toString() !in resultNames) {
                        try {
                            Files.deleteIfExists(p)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Progress of the parallel pack uploads of one sync; every emit runs under [progressLock].
     * [onProgress], when set, runs right after each emitted progress event (from the upload worker
     * thread, never the render thread); the final sync uses it to publish the closing phase.
     */
    private inner class UploadProgress(
        private val totalBytes: Long,
        packCount: Int,
        private val onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        private val progressLock = Any()
        private val finishedBytes = AtomicLong(0L)
        private val inFlight = LongArray(packCount)
        private var lastProgressMs = 0L

        private fun emitProgressLocked(done: Long, force: Boolean) {
            val now = System.currentTimeMillis()
            if (force || now - lastProgressMs >= PROGRESS_INTERVAL_MS) {
                lastProgressMs = now
                val clamped = done.coerceIn(0L, totalBytes)
                events(HostEvent.Progress(clamped, totalBytes))
                onProgress?.invoke(clamped, totalBytes)
            }
        }

        fun reportPackProgress(index: Int, doneInFile: Long, size: Long) {
            synchronized(progressLock) {
                inFlight[index] = doneInFile.coerceIn(0L, size)
                var sum = finishedBytes.get()
                for (v in inFlight) sum += v
                emitProgressLocked(sum, force = false)
            }
        }

        fun markPackFinished(index: Int, size: Long) {
            synchronized(progressLock) {
                inFlight[index] = 0L
                finishedBytes.addAndGet(size)
            }
        }

        fun emitFinal() {
            synchronized(progressLock) {
                emitProgressLocked(totalBytes, force = true)
            }
        }
    }

    /**
     * Writes the manifest of [generation]. Returns null when written; on a conflict the event the sync
     * ends with (a retry with a newer generation, up to three times, or "manifest exists").
     */
    private fun writeManifest(
        manifestPath: String,
        manifestBytes: ByteArray,
        allPacks: List<Path>,
        generation: Long,
        runGc: Boolean,
        attempt: Int,
        closingProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): HostEvent? {
        when (backend.writeIfMatch(manifestPath, manifestBytes, null)) {
            is CasResult.Ok -> Unit
            is CasResult.Conflict -> {
                deleteFiles(allPacks)
                minNextGeneration = generation + 1L
                // Somebody else writes copies of this world. Perhaps it is theirs by now.
                if (!lease.heartbeat(transports.get())) {
                    handleLeaseLost()
                    return HostEvent.LeaseLost
                }
                if (attempt < 3) {
                    PermaLan.LOG.warn("Manifest {} already exists; retrying with a newer generation", generation)
                    return syncNowAttempt(freshSave = false, runGc = runGc, attempt = attempt + 1, closingProgress = closingProgress)
                }
                val err = HostEvent.Error("manifest exists")
                events(err)
                return err
            }
        }
        return null
    }

    private fun contentOf(pack: Path): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(pack).use { it.transferTo(java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest)) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** After the head commit: records the new head locally, moves the uploaded packs to the cache and prunes it. */
    private fun adoptCommittedHead(manifestPath: String, finalManifest: Manifest, allPacks: List<Path>) {
        saveState(LocalState(lastHead = manifestPath))
        committedHead = manifestPath
        previous = finalManifest
        uploadedPacks.clear()
        uploadedGeneration = null
        movePacksToCache(allPacks)
        PackCache.prune(packsDir, finalManifest)
    }

    private fun reportUploaded(
        generation: Long,
        stats: SnapshotStats,
        packBytes: Long,
        startNanos: Long,
        runGc: Boolean,
        finalManifest: Manifest,
        steps: Steps,
    ): HostEvent {
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L
        PermaLan.LOG.info(
            "Uploaded world {} generation {} ({} chunks, {} bytes) in {} ms: {}",
            cloudId,
            generation,
            stats.chunksChanged,
            packBytes,
            elapsedMillis,
            steps,
        )
        val uploaded = HostEvent.Uploaded(generation, stats.chunksChanged, packBytes, elapsedMillis)
        events(uploaded)
        if (runGc) scheduleGc(finalManifest)
        return uploaded
    }

    /**
     * Cloud GC runs off the sync critical path on its own single-thread daemon executor, under
     * [syncLock] so it never overlaps an upload (an in-flight sync's packs are not referenced by
     * any manifest yet).
     */
    private fun scheduleGc(manifest: Manifest) {
        val gc = synchronized(stopLock) {
            if (!active) return
            gcExecutor ?: Executors.newSingleThreadExecutor { r ->
                Thread(r, "PermaLAN-GC").apply { isDaemon = true }
            }.also { gcExecutor = it }
        }
        try {
            gc.execute {
                syncLock.withLock {
                    // While the lease is offered to the next host a failed heartbeat does not mean it was lost.
                    if (!active || handingOff || handedOff) return@withLock
                    try {
                        // R4 fence: heartbeat verifies holder + epoch through CAS right before
                        // deleting anything, so a master that silently lost the lease cannot run
                        // GC and delete packs the new master just uploaded.
                        if (!lease.heartbeat(transports.get())) {
                            PermaLan.LOG.warn("Lease lost before cloud GC for {}; skipping GC", cloudId)
                            handleLeaseLost()
                            return@withLock
                        }
                        val keep = CloudGc.chooseKeep(backend.quota(), maxBackups, minBackups)
                        CloudGc.collect(backend, root, manifest, keep, history = keep >= maxBackups)
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Cloud GC failed for {}: {}", cloudId, e.message)
                    }
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to schedule cloud GC for {}: {}", cloudId, e.message)
        }
    }

    internal fun awaitGcForTest(timeoutMs: Long) {
        val gc = synchronized(stopLock) { gcExecutor } ?: return
        val done = CountDownLatch(1)
        try {
            gc.execute { done.countDown() }
        } catch (_: Exception) {
            return
        }
        try {
            done.await(timeoutMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun shutdownGcExecutor() {
        val gc = synchronized(stopLock) {
            val e = gcExecutor
            gcExecutor = null
            e
        } ?: return
        gc.shutdown()
        try {
            if (!gc.awaitTermination(GC_SHUTDOWN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                gc.shutdownNow()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            gc.shutdownNow()
        }
    }

    fun stopAsync(onFinished: () -> Unit = {}) {
        val alreadyInactive = synchronized(stopLock) {
            heartbeatFuture?.cancel(false)
            uploadFuture?.cancel(false)
            heartbeatFuture = null
            uploadFuture = null
            if (!active) {
                executor?.shutdownNow()
                executor = null
                true
            } else {
                false
            }
        }
        if (alreadyInactive) {
            shutdownGcExecutor()
            onFinished()
            return
        }

        val thread = Thread({
            try {
                if (active) {
                    runFinalSync(freshSave = false, runGc = false)
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Final sync failed for {}: {}", cloudId, e.message)
            } finally {
                releaseLeaseAndShutdown()
                onFinished()
            }
        }, "PermaLAN-FinalSync").apply { isDaemon = false }
        thread.start()
    }

    /**
     * Stops the session, optionally waiting for a final sync. The join timeout defaults to
     * [FINAL_SYNC_BUDGET_MILLIS], the worst-case total of [ExitSync]'s budget (180 s base,
     * each retry adding one per-attempt share plus its wait), so the caller waits exactly as
     * long as the exit save screen can and the screen and the upload thread end together.
     */
    fun stop(finalSync: Boolean, finalTimeoutMillis: Long = FINAL_SYNC_BUDGET_MILLIS) {
        synchronized(stopLock) {
            heartbeatFuture?.cancel(false)
            uploadFuture?.cancel(false)
            heartbeatFuture = null
            uploadFuture = null
        }

        if (finalSync && active) {
            val thread = Thread({
                if (active) {
                    runFinalSync(freshSave = false, runGc = false)
                }
            }, "PermaLAN-FinalSync").apply { isDaemon = true }
            thread.start()
            try {
                thread.join(finalTimeoutMillis.coerceAtLeast(1L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (thread.isAlive) {
                PermaLan.LOG.warn("Final sync timed out after {} ms for {}", finalTimeoutMillis, cloudId)
                thread.interrupt()
            }
        }

        releaseLeaseAndShutdown()
    }

    /** Marks the session inactive, releases the lease unless it was lost, and shuts both executors down. */
    private fun releaseLeaseAndShutdown() {
        synchronized(stopLock) {
            val wasActive = active
            active = false
            if (wasActive && !leaseLostEmitted.get()) {
                try {
                    // A refused release leaves the lease HOSTING with a fresh heartbeat, and guests keep
                    // trying to reach a host that is gone until the TTL runs out (B43): say so, and try once
                    // more after a moment, since the refusal may be a storage hiccup rather than a takeover.
                    if (!lease.release()) {
                        PermaLan.LOG.warn("Lease release for {} was refused; retrying once", cloudId)
                        Thread.sleep(RELEASE_RETRY_DELAY_MS)
                        if (!lease.release()) {
                            PermaLan.LOG.warn(
                                "Lease release for {} refused again; guests will wait for the lease to expire",
                                cloudId,
                            )
                        }
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to release lease for {}: {}", cloudId, e.message)
                }
            }
            executor?.shutdownNow()
            executor = null
        }
        shutdownGcExecutor()
    }

    /**
     * Marks the lease as closing (B46) before the server kicks its players, so guests see "the host
     * is saving" from their first look instead of retrying P2P against a server that is going away.
     * Blocking (one lease write); false when the lease is no longer held or the write failed.
     */
    fun publishClosing(): Boolean = try {
        active && lease.setStartPhase(LeaseManager.PHASE_CLOSING, null)
    } catch (e: Exception) {
        PermaLan.LOG.debug("Could not publish the closing phase for {}: {}", cloudId, e.javaClass.simpleName)
        false
    }

    /**
     * Final sync on exit: retries transient errors (up to two more attempts, after 3 s and 8 s),
     * publishes each attempt and any retry wait so the exit screen can explain it, tells
     * [ExitSync] when each attempt starts and when a retry is pending (which keeps its timeout
     * deadline alive), and records a still-failing upload in [ExitSync.lastExitError] only when
     * all attempts are over so the UI can surface one failure toast.
     */
    private fun runFinalSync(freshSave: Boolean, runGc: Boolean): HostEvent {
        val closing = ClosingReporter()
        closing.begin()
        val maxAttempts = FINAL_SYNC_RETRY_DELAYS.size + 1
        var failures = 0
        var lastError: String
        while (true) {
            val attempt = failures + 1
            ExitSync.beginAttempt(attempt, maxAttempts)
            val result = try {
                syncNowAttempt(freshSave, runGc, 0, closing::onProgress)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Final sync failed for {}: {}", cloudId, e.message)
                HostEvent.Error(e.message ?: e.javaClass.simpleName)
            }
            when (result) {
                is HostEvent.Uploaded, is HostEvent.NothingChanged -> {
                    ExitSync.lastExitError = null
                    return result
                }
                is HostEvent.Error -> {
                    lastError = result.message
                    PermaLan.LOG.warn("Final sync failed for {}: {}", cloudId, lastError)
                    if (lastError == "Session is not active") return result
                    if (failures >= FINAL_SYNC_RETRY_DELAYS.size) {
                        ExitSync.lastExitError = lastError
                        return result
                    }
                    val delay = FINAL_SYNC_RETRY_DELAYS[failures]
                    failures++
                    ExitSync.awaitRetry(attempt, maxAttempts, shortReason(lastError), System.currentTimeMillis() + delay)
                    try {
                        Thread.sleep(delay)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        ExitSync.lastExitError = lastError
                        return result
                    }
                }
                else -> return result
            }
        }
    }

    /**
     * Publishes [LeaseManager.PHASE_CLOSING] with the upload percent to the held lease while the final
     * sync runs, so guests wait instead of trying to reach a host that has stopped serving. Writes come
     * from the upload progress callback (a worker thread, never the render thread), at most once every
     * [CLOSING_PHASE_INTERVAL_MS] and only after the percent moved by at least [CLOSING_PHASE_MIN_STEP]
     * points, whichever comes later. A false result means the lease is no longer held; exceptions are
     * logged at DEBUG so they never abort the final sync.
     */
    private inner class ClosingReporter {
        private val lock = Any()
        private var lastSentAt = 0L
        private var lastSentPct = 0

        fun begin() {
            synchronized(lock) {
                lastSentAt = System.currentTimeMillis()
                lastSentPct = 0
                // No percent until the upload really moves: the save and pack step before it took ~12 s
                // and guests read "0 %" all that time.
                publish(null)
            }
        }

        fun onProgress(doneBytes: Long, totalBytes: Long) {
            if (totalBytes <= 0L) return
            val pct = ((doneBytes.coerceIn(0L, totalBytes) * 100L) / totalBytes).toInt().coerceIn(0, 100)
            synchronized(lock) {
                val now = System.currentTimeMillis()
                if (now - lastSentAt < CLOSING_PHASE_INTERVAL_MS) return
                if (pct - lastSentPct < CLOSING_PHASE_MIN_STEP) return
                lastSentAt = now
                lastSentPct = pct
                publish(pct)
            }
        }

        private fun publish(pct: Int?) {
            try {
                if (!lease.setStartPhase(LeaseManager.PHASE_CLOSING, pct)) {
                    PermaLan.LOG.debug("Closing phase {} not published for {}: lease no longer held", pct, cloudId)
                }
            } catch (e: Exception) {
                PermaLan.LOG.debug("Could not publish closing phase {} for {}: {}", pct, cloudId, e.javaClass.simpleName)
            }
        }
    }

    /**
     * Confirms every uploaded pack is present in the cloud with the expected size. Any missing or
     * wrong-size pack is re-uploaded once; if it is still wrong the sync aborts (no manifest is
     * written) so the world head never points at incomplete data.
     */
    private fun verifyUploadedPacks(packs: List<Path>, packSizes: List<Long>) {
        if (packs.isEmpty()) return
        // Backends that allow duplicate names (Drive) may list a pack more than once: any copy with
        // the right size counts (B48).
        val remoteByName = backend.list("$root/packs").groupBy { it.path.substringAfterLast('/') }
        val bad = ArrayList<Int>()
        for (i in packs.indices) {
            val copies = remoteByName[packs[i].fileName.toString()].orEmpty()
            // More than one copy: upload again, which leaves a single good copy on Drive.
            if (copies.size > 1 || copies.none { it.size == packSizes[i] }) bad.add(i)
        }
        if (bad.isEmpty()) return
        for (i in bad) {
            val pack = packs[i]
            val remotePath = "$root/packs/${pack.fileName}"
            try {
                backend.upload(remotePath, pack) {}
            } catch (e: Exception) {
                throw IOException("Pack upload incomplete: ${pack.fileName}", e)
            }
        }
        val afterByName = backend.list("$root/packs").groupBy { it.path.substringAfterLast('/') }
        for (i in bad) {
            val pack = packs[i]
            val copies = afterByName[pack.fileName.toString()].orEmpty()
            if (copies.none { it.size == packSizes[i] }) {
                throw IOException("Pack upload incomplete: ${pack.fileName}")
            }
        }
    }

    private fun uploadPacks(
        packs: List<Path>,
        packSizes: List<Long>,
        reportProgress: (index: Int, doneInFile: Long, size: Long) -> Unit,
        markFinished: (index: Int, size: Long) -> Unit,
    ) {
        if (packs.isEmpty()) return
        val parallelism = backend.uploadParallelism.coerceAtLeast(1)
        val threadCounter = AtomicInteger(1)
        val pool = Executors.newFixedThreadPool(parallelism) { r ->
            Thread(r, "PermaLAN-Upload-${threadCounter.getAndIncrement()}").apply { isDaemon = true }
        }
        val futures = ArrayList<Future<Unit>>(packs.size)
        try {
            val ecs = ExecutorCompletionService<Unit>(pool)
            for (i in packs.indices) {
                val pack = packs[i]
                val size = packSizes[i]
                val remotePath = "$root/packs/${pack.fileName}"
                if (uploadedPacks[remotePath].let { it != null && it == contentOf(pack) }) {
                    // Verified in the cloud by an earlier attempt of this generation: no new upload.
                    markFinished(i, size)
                    continue
                }
                futures.add(
                    ecs.submit(
                        Callable {
                            if (Thread.currentThread().isInterrupted) {
                                throw InterruptedException("Upload cancelled")
                            }
                            backend.upload(remotePath, pack) { fileDone ->
                                reportProgress(i, fileDone, size)
                            }
                            markFinished(i, size)
                        },
                    ),
                )
            }
            repeat(futures.size) {
                try {
                    ecs.take().get()
                } catch (e: ExecutionException) {
                    futures.forEach { it.cancel(true) }
                    val cause = e.cause
                    if (cause is Throwable) throw cause
                    throw e
                }
            }
        } finally {
            futures.forEach { it.cancel(true) }
            pool.shutdownNow()
        }
    }

    fun checkLease() {
        runCatching { synchronized(stopLock) { executor }?.execute(::runHeartbeat) } // closed in this very moment otherwise
    }

    private fun runHeartbeat() {
        if (!active || handingOff) return
        val ok = try {
            if (!settleLease()) return
            lease.heartbeat(transports.get())
        } catch (e: Exception) {
            PermaLan.LOG.warn("Lease heartbeat failed for {}: {}", cloudId, e.message)
            return
        }
        if (!ok) {
            handleLeaseLost()
        }
    }

    /** Copy of the world in the cloud that this session has started from or uploaded last. */
    @Volatile
    var committedHead: String? = null
        private set

    /** Between [beginHandoff] and its end: no uploads and no heartbeats. */
    @Volatile
    private var handingOff = false

    /** The world now belongs to another player's computer, and this one must not upload it. */
    @Volatile
    var handedOff = false
        private set

    /**
     * Offers the lease to [to], who may take it from now on. Until then it is still ours ([cancelHandoff]).
     * False when an upload is running that does not end soon, or the cloud did not accept it.
     */
    fun beginHandoff(to: Holder): Boolean {
        periodicPaused = true
        if (!syncLock.tryLock(HANDOFF_SYNC_WAIT_SECONDS, TimeUnit.SECONDS)) {
            periodicPaused = false
            return false
        }
        try {
            if (!active) return false
            handingOff = true
            offeredTo = to
            return try {
                lease.release(handoffTo = to)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not offer the lease of {}: {}", cloudId, e.message)
                false
            }
        } finally {
            syncLock.unlock()
        }
    }

    enum class TakeBack { OURS, THEIRS, LOST }

    /** The offer could not be read back: the lease has to be taken again before anything is written. */
    @Volatile
    private var leaseInDoubt = false

    @Volatile
    private var offeredTo: Holder? = null

    /**
     * Takes the lease back. THEIRS when the other player already has it: the world is theirs. LOST when somebody else
     * has it, as when it is lost in any other way.
     */
    fun cancelHandoff(): TakeBack {
        if (!active) return TakeBack.LOST
        repeat(3) { attempt ->
            try {
                when (val r = lease.tryAcquire(transports.get(), modsHash, mcVersion)) {
                    is AcquireResult.Acquired -> {
                        handingOff = false
                        periodicPaused = false
                        return TakeBack.OURS
                    }
                    is AcquireResult.HeldBy -> {
                        if (r.lease.holder?.id == offeredTo?.id) return TakeBack.THEIRS
                        handleLeaseLost()
                        return TakeBack.LOST
                    }
                    is AcquireResult.LostRace -> Unit // read again: it is either ours or theirs
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not take the lease of {} back: {}", cloudId, e.message)
                Thread.sleep(1_000L * (attempt + 1))
            }
        }
        // Unknown: as after any other network failure, the lease decides, before the next upload or heartbeat.
        leaseInDoubt = true
        handingOff = false
        periodicPaused = false
        return TakeBack.OURS
    }

    /** False when the lease turned out to be somebody else's. Throws while the cloud does not answer. */
    private fun settleLease(): Boolean {
        if (!leaseInDoubt) return true
        return when (lease.tryAcquire(transports.get(), modsHash, mcVersion)) {
            is AcquireResult.Acquired -> {
                leaseInDoubt = false
                true
            }
            is AcquireResult.HeldBy -> {
                handleLeaseLost()
                false
            }
            is AcquireResult.LostRace -> throw java.io.IOException("the lease changed meanwhile")
        }
    }

    /**
     * Waits until the next host has taken the lease. False when it is still free after [millis]: then nobody would
     * ever upload the world. When the cloud does not answer, the other player's word (it has the world) counts.
     */
    fun awaitHandoffTaken(millis: Long): Boolean {
        val until = System.nanoTime() + millis * 1_000_000
        while (true) {
            val holder = try {
                when (val s = lease.status()) {
                    is LeaseStatus.Alive -> s.lease.holder
                    is LeaseStatus.Handoff -> s.lease.holder
                    is LeaseStatus.Expired -> s.lease.holder
                    else -> null
                }?.id
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not read the lease of {}: {}", cloudId, e.message)
                if (System.nanoTime() > until) return true
                self.id
            }
            if (holder != null && holder != self.id) return true
            if (System.nanoTime() > until) return false
            Thread.sleep(500)
        }
    }

    /** The other player has the lease and the world. This session ends without uploading. */
    fun confirmHandoff() {
        handedOff = true
    }

    /**
     * After the server has written its files: they are the same world the other player has, so they are not progress
     * that was never uploaded.
     */
    fun finishHandedOff() {
        synchronized(stopLock) {
            active = false
            heartbeatFuture?.cancel(false)
            uploadFuture?.cancel(false)
            executor?.shutdownNow()
            executor = null
        }
        committedHead?.let { saveState(LocalState(lastHead = it)) }
        shutdownGcExecutor()
    }

    private fun handleLeaseLost() {
        synchronized(stopLock) {
            active = false
            heartbeatFuture?.cancel(false)
            uploadFuture?.cancel(false)
            heartbeatFuture = null
            uploadFuture = null
            executor?.shutdownNow()
            executor = null
        }
        if (leaseLostEmitted.compareAndSet(false, true)) {
            events(HostEvent.LeaseLost)
        }
    }

    private fun loadState(): LocalState {
        if (!Files.isRegularFile(stateFile)) return LocalState(null)
        return try {
            gson.fromJson(Files.readString(stateFile, Charsets.UTF_8), LocalState::class.java) ?: LocalState(null)
        } catch (_: Exception) {
            LocalState(null)
        }
    }

    private fun saveState(state: LocalState) {
        AtomicFiles.writeAtomic(stateFile, gson.toJson(state))
    }

    private fun clearDirectory(dir: Path) {
        if (Files.exists(dir)) {
            Files.walk(dir).use { stream ->
                stream.filter { it != dir }
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach { Files.deleteIfExists(it) }
            }
        }
        Files.createDirectories(dir)
    }

    /** Sizes of "*.pack" files currently in the local cache [packsDir], keyed by file name. */
    private fun localPackSizes(): Map<String, Long> {
        val result = HashMap<String, Long>()
        try {
            if (!Files.isDirectory(packsDir)) return result
            Files.list(packsDir).use { stream ->
                for (p in stream) {
                    val name = p.fileName.toString()
                    if (name.startsWith(".") || !name.endsWith(".pack")) continue
                    if (!Files.isRegularFile(p)) continue
                    try {
                        result[name] = Files.size(p)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.debug("Could not list pack cache {}: {}", packsDir, e.toString())
        }
        return result
    }

    /** Moves uploaded packs from outgoingDir into the shared download cache (packsDir). */
    private fun movePacksToCache(packs: List<Path>) {
        if (packs.isEmpty()) return
        try {
            Files.createDirectories(packsDir)
        } catch (e: Exception) {
            PermaLan.LOG.debug("Could not create pack cache {}: {}", packsDir, e.toString())
        }
        for (p in packs) {
            try {
                Files.move(p, packsDir.resolve(p.fileName.toString()), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                PermaLan.LOG.debug("Could not move uploaded pack {} into cache: {}", p.fileName, e.toString())
                try {
                    Files.deleteIfExists(p)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun deleteFiles(paths: List<Path>) {
        for (p in paths) {
            Files.deleteIfExists(p)
        }
    }

    private data class LocalState(val lastHead: String? = null)

    /** [head]: the copy in the cloud that has the files as they are listed here, size and time. */
    private class StoredStamps(val head: String? = null, val files: Map<String, List<Long>>? = null)

    /** The first copy of a session need not read again what has not changed since the last one of this computer. */
    private fun loadStamps(head: String?): FileStamps? = try {
        val stored = if (Files.isRegularFile(stampsFile)) gson.fromJson(Files.readString(stampsFile), StoredStamps::class.java) else null
        val manifest = previous
        if (stored?.files == null || head == null || stored.head != head || manifest == null) null
        else FileStamps(manifest.generation, stored.files.mapValues { FileStamps.Stamp(it.value[0], it.value[1]) })
    } catch (e: Exception) {
        PermaLan.LOG.info("The list of unchanged files cannot be used: {}", e.toString())
        null
    }

    private fun saveStamps(head: String, stamps: FileStamps) {
        try {
            AtomicFiles.writeAtomic(stampsFile, gson.toJson(StoredStamps(head, stamps.files.mapValues { listOf(it.value.size, it.value.modifiedMillis) })))
        } catch (e: Exception) {
            PermaLan.LOG.info("The list of unchanged files could not be saved: {}", e.toString())
        }
    }

    /** How long each part of an upload took, for the log. */
    private class Steps {
        private var last = System.nanoTime()
        private val all = ArrayList<String>()

        fun done(what: String) {
            val now = System.nanoTime()
            all.add("$what ${(now - last) / 1_000_000}")
            last = now
        }

        override fun toString() = all.joinToString(", ")
    }

    companion object {
        private const val PROGRESS_INTERVAL_MS = 500L

        /** So much room in the cloud is worth a longer wait when leaving. */
        private const val WORTH_WAITING_BYTES = 256L shl 20
        private const val CLOSING_PHASE_INTERVAL_MS = 3_000L
        private const val CLOSING_PHASE_MIN_STEP = 10
        private const val HANDOFF_SYNC_WAIT_SECONDS = 8L
        private const val RELEASE_RETRY_DELAY_MS = 1_500L
        private const val FALLBACK_CHECK_INTERVAL_MILLIS = 30_000L
        private const val FALLBACK_EXTRA_MILLIS = 120_000L
        private const val MAX_BACKOFF_INTERVAL_MILLIS = 60 * 60_000L
        /** Save + settle + copy longer than this counts as a slow disk. */
        internal const val SLOW_PREPARE_MILLIS = 20_000L
        private const val MAX_SLOW_DISK_LEVEL = 2
        private const val FAST_SYNCS_TO_RECOVER = 3
        private const val GC_SHUTDOWN_TIMEOUT_MILLIS = 2_000L
        private val FINAL_SYNC_RETRY_DELAYS = longArrayOf(3_000L, 8_000L)

        /** Same worst-case total as ExitSync's exit deadline, so [stop]'s join and the save screen end together. */
        private val FINAL_SYNC_BUDGET_MILLIS: Long =
            ExitSync.worstCaseBudgetMillis(FINAL_SYNC_RETRY_DELAYS.size + 1, FINAL_SYNC_RETRY_DELAYS.sum())
        private val gson = GsonBuilder().serializeNulls().disableHtmlEscaping().create()
    }
}
