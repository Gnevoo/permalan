// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gscript

import dev.permalan.host.HostEvent
import dev.permalan.host.HostSession
import dev.permalan.lease.Holder
import dev.permalan.sync.LocalPackStore
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.SnapshotBuilder
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.WorldMaterializer
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Live round trip against a real Apps Script bridge. Enabled only when
 * PERMALAN_GSCRIPT_URL (the /exec URL) and PERMALAN_LIVE_WORLD (a world folder to copy) are set.
 * Writes a report to build/gscript-live-report.txt and deletes everything it uploads.
 */
@EnabledIfEnvironmentVariable(named = "PERMALAN_GSCRIPT_URL", matches = "https://.+")
class GoogleScriptLiveTest {

    @Test
    fun uploadDownloadRoundTrip(@TempDir tmp: Path) {
        val report = StringBuilder()
        fun log(s: String) { report.appendLine(s); println(s) }
        val backend = GoogleScriptBackend(System.getenv("PERMALAN_GSCRIPT_URL"))
        val world = Paths.get(System.getenv("PERMALAN_LIVE_WORLD"))
        val cloudId = "livetest-" + UUID.randomUUID().toString().take(8)
        val root = "worlds/$cloudId"
        try {
            val q = backend.quota()
            log("quota: free ${(q.freeBytes) shr 20} MiB of ${q.totalBytes shr 20} MiB; skew probe ${backend.serverTimeMillis() - System.currentTimeMillis()} ms")

            val events = mutableListOf<HostEvent>()
            val session = HostSession(
                backend = backend, cloudId = cloudId, self = Holder("live-test", "LiveTest"),
                modsHash = "live", mcVersion = "1.21.1", cacheDir = tmp.resolve("cache"),
                prepareStaging = { staging, _ -> StagingMirror.mirror(world, staging) },
                events = { synchronized(events) { events.add(it) } },
                uploadIntervalMillis = 3_600_000, heartbeatIntervalMillis = 3_600_000,
            )
            val t0 = System.nanoTime()
            assertTrue(session.start(), "start failed: $events")
            // start() schedules the initial upload immediately; wait for its result
            var uploaded: HostEvent.Uploaded? = null
            val deadline = System.currentTimeMillis() + 15 * 60_000
            while (uploaded == null && System.currentTimeMillis() < deadline) {
                synchronized(events) {
                    events.firstOrNull { it is HostEvent.Error }?.let { error("upload error: $it") }
                    uploaded = events.filterIsInstance<HostEvent.Uploaded>().firstOrNull()
                }
                Thread.sleep(500)
            }
            val up = assertIs<HostEvent.Uploaded>(uploaded)
            log("upload: generation ${up.generation}, ${up.chunksChanged} chunks, ${up.bytes shr 10} KiB in ${up.millis} ms " +
                "(%.2f MiB/s)".format(up.bytes / 1048576.0 / (up.millis / 1000.0)))
            session.stop(finalSync = false)
            log("session wall time ${(System.nanoTime() - t0) / 1_000_000} ms")

            // download: manifest + whole packs, then rebuild the world locally
            val t1 = System.nanoTime()
            val manifestBytes = backend.readSmall("$root/manifests/${up.generation}.json")!!.bytes
            val manifest = ManifestJson.fromJson(String(manifestBytes, Charsets.UTF_8))
            val packsDir = tmp.resolve("dl-packs")
            Files.createDirectories(packsDir)
            val packs = backend.list("$root/packs/")
            for (p in packs) backend.download(p.path, packsDir.resolve(p.path.substringAfterLast('/')))
            val restored = tmp.resolve("restored")
            WorldMaterializer.materialize(manifest, restored, LocalPackStore(packsDir))
            log("download: ${packs.size} packs + materialize in ${(System.nanoTime() - t1) / 1_000_000} ms")

            // compare: a fresh snapshot of the restored world must have identical content hashes
            val again = SnapshotBuilder().build(restored, null, 1, tmp.resolve("verify-packs")).manifest
            assertEquals(manifest.files.mapValues { it.value.hash }, again.files.mapValues { it.value.hash })
            assertEquals(
                manifest.regions.mapValues { r -> r.value.chunks.mapValues { it.value.ref.hash } },
                again.regions.mapValues { r -> r.value.chunks.mapValues { it.value.ref.hash } },
            )
            log("verify: restored world identical (${manifest.files.size} files, ${manifest.regions.values.sumOf { it.chunks.size }} chunks)")
        } finally {
            for (sub in listOf("packs/", "manifests/", "")) {
                runCatching { backend.list("$root/$sub").forEach { backend.delete(it.path) } }
            }
            log("cleanup done")
            Files.createDirectories(Paths.get("build"))
            Paths.get("build/gscript-live-report.txt").writeText(report.toString())
        }
    }
}
