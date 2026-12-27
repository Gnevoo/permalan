// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.dropbox

import dev.permalan.cloud.CasResult
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.Transport
import dev.permalan.sync.BlobSource
import dev.permalan.sync.ItemRef
import dev.permalan.sync.ManifestJson
import dev.permalan.sync.SnapshotBuilder
import dev.permalan.sync.WorldMaterializer
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.net.http.HttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Live test against a real Dropbox app folder. Runs only when PERMALAN_DROPBOX_APP_KEY is set.
 * First run opens the browser for authorization and stores the refresh token in
 * ~/.permalan/dropbox-live-test.json (outside the project). Results go to build/live-test-report.txt.
 */
@EnabledIfEnvironmentVariable(named = "PERMALAN_DROPBOX_APP_KEY", matches = ".+")
class DropboxLiveTest {
    private val appKey = System.getenv("PERMALAN_DROPBOX_APP_KEY")
    private val report = StringBuilder()
    private fun log(s: String) { report.appendLine(s); println(s) }

    private fun refreshToken(): String {
        val file = Paths.get(System.getProperty("user.home"), ".permalan", "dropbox-live-test.json")
        if (Files.exists(file)) {
            val m = com.google.gson.Gson().fromJson(file.readText(), Map::class.java)
            return m["refreshToken"] as String
        }
        val redirect = "http://127.0.0.1:53682/callback"
        val pkce = newPkce()
        val state = UUID.randomUUID().toString()
        LoopbackReceiver(53682).use { rx ->
            val url = authorizeUrl(appKey, pkce, redirect, state)
            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
            val code = rx.awaitCode(state, 300_000)
            val tokens = exchangeCode(HttpClient.newHttpClient(), appKey = appKey, code = code, pkce = pkce, redirectUri = redirect)
            val rt = requireNotNull(tokens.refreshToken) { "no refresh token returned" }
            Files.createDirectories(file.parent)
            file.writeText(com.google.gson.Gson().toJson(mapOf("refreshToken" to rt)))
            return rt
        }
    }

    @Test
    fun endToEnd(@TempDir tmp: Path) {
        val backend = DropboxBackend(appKey, refreshToken())
        val root = "livetest-" + System.currentTimeMillis()
        try {
            val q = backend.quota()
            log("quota: used=${q.usedBytes / 1_048_576} MiB total=${q.totalBytes / 1_048_576} MiB")
            log("server clock skew ms: ${backend.serverTimeMillis() - System.currentTimeMillis()}")

            // CAS on a small file
            val first = backend.writeIfMatch("$root/cas.json", "v1".toByteArray(), null)
            assertIs<CasResult.Ok>(first)
            assertIs<CasResult.Conflict>(backend.writeIfMatch("$root/cas.json", "dup".toByteArray(), null))
            val second = backend.writeIfMatch("$root/cas.json", "v2".toByteArray(), first.etag)
            assertIs<CasResult.Ok>(second)
            assertIs<CasResult.Conflict>(backend.writeIfMatch("$root/cas.json", "stale".toByteArray(), first.etag))
            log("CAS: create-only, update, stale-update conflict -> OK")

            // Lease race between two managers
            val a = LeaseManager(backend, "$root/lease.json", Holder("a", "Alex"))
            val b = LeaseManager(backend, "$root/lease.json", Holder("b", "Bob"))
            val ra = a.tryAcquire(listOf(Transport("lan", "127.0.0.1:25565")), "mods", "1.21.1")
            assertIs<AcquireResult.Acquired>(ra)
            assertIs<AcquireResult.HeldBy>(b.tryAcquire(emptyList(), "mods", "1.21.1"))
            log("Lease: A acquired, B HeldBy -> OK")

            // Snapshot -> upload -> materialize
            val world = tmp.resolve("world")
            Files.createDirectories(world.resolve("region"))
            val rnd = Random(42)
            Files.write(world.resolve("level.dat"), rnd.nextBytes(3000))
            val chunks = (0 until 60).map { ChunkEntry(it * 7 % 1024, 1700000000 + it, 2, false, rnd.nextBytes(rnd.nextInt(500, 20000))) }
                .distinctBy { it.index }
            RegionCodec.write(world.resolve("region/r.0.0.mca"), chunks)
            val packsDir = tmp.resolve("packs")
            Files.createDirectories(packsDir)
            val snap = SnapshotBuilder().build(world, null, 1, packsDir)
            var t = System.currentTimeMillis()
            for (p in snap.packs) backend.upload("$root/packs/${p.fileName}", p)
            val manifestPath = "$root/manifests/1.json"
            backend.writeIfMatch(manifestPath, ManifestJson.toJson(snap.manifest).toByteArray(), null)
            assertTrue(a.commitHead(manifestPath))
            log("upload: ${snap.packs.size} pack(s), ${snap.stats.bytesWritten / 1024} KiB in ${System.currentTimeMillis() - t} ms")

            t = System.currentTimeMillis()
            val remote = object : BlobSource {
                override fun read(ref: ItemRef): ByteArray = backend.readRange("$root/packs/${ref.pack}", ref.offset, ref.length)
            }
            val restored = tmp.resolve("restored")
            val manifest = ManifestJson.fromJson(String(backend.readSmall(manifestPath)!!.bytes))
            WorldMaterializer.materialize(manifest, restored, remote)
            log("download+materialize (${chunks.size} ranged reads) in ${System.currentTimeMillis() - t} ms")
            assertContentEquals(Files.readAllBytes(world.resolve("level.dat")), Files.readAllBytes(restored.resolve("level.dat")))
            assertEquals(RegionCodec.read(world.resolve("region/r.0.0.mca")).entries, RegionCodec.read(restored.resolve("region/r.0.0.mca")).entries)
            log("restored world identical -> OK")
            log("files in app folder under $root: ${backend.list(root).size}")
        } finally {
            backend.list(root).forEach { backend.delete(it.path) }
            backend.delete(root)
            log("cleanup done")
            Paths.get("build", "live-test-report.txt").writeText(report.toString())
        }
    }
}
