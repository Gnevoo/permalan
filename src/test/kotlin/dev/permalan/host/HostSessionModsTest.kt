// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseJson
import dev.permalan.lease.LeaseState
import dev.permalan.sync.StagingMirror
import dev.permalan.sync.region.ChunkEntry
import dev.permalan.sync.region.RegionCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostSessionModsTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-mods"
    private val alice = Holder("id-alice", "Alice")

    private fun createTinyWorld(dir: Path, rng: Random = Random(7)): Path {
        Files.createDirectories(dir.resolve("region"))
        Files.write(dir.resolve("level.dat"), rng.nextBytes(1024))
        val chunks = listOf(
            ChunkEntry(
                index = 0,
                timestamp = 12345,
                compressionType = 2,
                external = false,
                payload = rng.nextBytes(256),
            ),
        )
        RegionCodec.write(dir.resolve("region/r.0.0.mca"), chunks)
        return dir
    }

    private fun newSession(
        backend: LocalFolderBackend,
        cacheDir: Path,
        worldDir: Path,
        events: LinkedBlockingQueue<HostEvent>,
        modList: List<String>,
        mayChangeMods: Boolean = true,
        worldMods: dev.permalan.mods.WorldMods? = null,
        clock: () -> Long,
    ): HostSession = HostSession(
        backend = backend,
        cloudId = cloudId,
        self = alice,
        modsHash = "mods-hash",
        mcVersion = "1.21.1",
        cacheDir = cacheDir,
        prepareStaging = { staging, _ -> StagingMirror.mirror(worldDir, staging) },
        events = { events.add(it) },
        uploadIntervalMillis = 3_600_000L,
        heartbeatIntervalMillis = 3_600_000L,
        leaseClock = clock,
        modList = modList,
        worldMods = worldMods,
        mayChangeMods = { mayChangeMods },
        touchesWorld = { it != "zoom" },
    )

    private fun awaitNonProgressEvent(events: LinkedBlockingQueue<HostEvent>): HostEvent {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1L)
            val ev = events.poll(remainingMs, TimeUnit.MILLISECONDS)
                ?: throw AssertionError("Timed out waiting for HostEvent")
            if (ev !is HostEvent.Progress && ev !is HostEvent.SyncStarted) return ev
        }
    }

    @Test
    fun `mod list check writes mods json, blocks on missing, warns and updates on extra or changed`() {
        val cloudDir = tmp.resolve("cloud")
        val worldDir = createTinyWorld(tmp.resolve("world"))
        val cacheDir = tmp.resolve("cache")
        val now = 1_000_000L
        val backend = LocalFolderBackend(cloudDir, clock = { now })
        val modsPath = "worlds/$cloudId/mods.json"

        // 1. First session with [a@1, b@1] writes mods.json
        val events1 = LinkedBlockingQueue<HostEvent>()
        val s1 = newSession(backend, cacheDir, worldDir, events1, listOf("a@1", "b@1")) { now }
        try {
            assertTrue(s1.start())
            assertTrue(s1.active)
            assertIs<HostEvent.Uploaded>(awaitNonProgressEvent(events1))
            assertNull(events1.poll())

            val written = backend.readSmall(modsPath)
            assertNotNull(written)
            assertEquals(listOf("a@1", "b@1"), ModList.fromJson(written.bytes))
        } finally {
            s1.stop(finalSync = false)
        }

        // 2. Session with [a@1] -> start false + blocking ModsMismatch(missing b), lease released
        val events2 = LinkedBlockingQueue<HostEvent>()
        val s2 = newSession(backend, cacheDir, worldDir, events2, listOf("a@1")) { now }
        assertFalse(s2.start())
        assertFalse(s2.active)
        val mismatchBlocking = assertIs<HostEvent.ModsMismatch>(awaitNonProgressEvent(events2))
        assertTrue(mismatchBlocking.diff.blocking)
        assertEquals(listOf("b"), mismatchBlocking.diff.missing)
        assertEquals(emptyList(), mismatchBlocking.diff.extra)
        assertEquals(emptyList(), mismatchBlocking.diff.changed)

        val leaseAfterBlock = LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes)
        assertEquals(LeaseState.IDLE, leaseAfterBlock.state)
        assertEquals(listOf("a@1", "b@1"), ModList.fromJson(backend.readSmall(modsPath)!!.bytes))

        // 3. Session with [a@1, b@2, c@1] -> start true + non-blocking ModsMismatch(extra c, changed b) + updates mods.json
        val events3 = LinkedBlockingQueue<HostEvent>()
        val s3 = newSession(backend, cacheDir, worldDir, events3, listOf("a@1", "b@2", "c@1")) { now }
        try {
            assertTrue(s3.start())
            assertTrue(s3.active)
            val mismatchWarn = assertIs<HostEvent.ModsMismatch>(awaitNonProgressEvent(events3))
            assertFalse(mismatchWarn.diff.blocking)
            assertEquals(emptyList(), mismatchWarn.diff.missing)
            assertEquals(listOf("c"), mismatchWarn.diff.extra)
            assertEquals(listOf(ModChange("b", "1", "2")), mismatchWarn.diff.changed)
            // Already in the cloud: no upload on entry, the first one waits for the normal interval.
            assertNotNull(s3.nextSyncInMillis())
            assertNull(events3.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS))

            val updated = backend.readSmall(modsPath)
            assertNotNull(updated)
            assertEquals(listOf("a@1", "b@2", "c@1"), ModList.fromJson(updated.bytes))
        } finally {
            s3.stop(finalSync = false)
        }

        // 4. The world has a library this host lacks, and the loader changed: hosting starts, nothing is reported
        backend.writeIfMatch(
            modsPath,
            ModList.toJson(listOf("a@1", "b@2", "c@1", "architectury@13", "forge@47.4.32")),
            backend.readSmall(modsPath)!!.etag,
        )
        val events4 = LinkedBlockingQueue<HostEvent>()
        val s4 = newSession(backend, cacheDir, worldDir, events4, listOf("a@1", "b@2", "c@1", "forge@47.3.0")) { now }
        try {
            assertTrue(s4.start())
            Thread.sleep(300)
            assertTrue(events4.none { it is HostEvent.ModsMismatch })
        } finally {
            s4.stop(finalSync = false)
        }

        // 5. The world's settings ignore b: a host without it may open the world, and mods.json says so
        dev.permalan.world.WorldSettingsStore.write(
            backend, cloudId, dev.permalan.world.WorldSettings(ignoredMods = listOf("b")), null,
        )
        val events5 = LinkedBlockingQueue<HostEvent>()
        val s5 = newSession(backend, cacheDir, worldDir, events5, listOf("a@1", "c@1")) { now }
        try {
            assertTrue(s5.start())
            Thread.sleep(300)
            assertTrue(events5.none { it is HostEvent.ModsMismatch })
            assertTrue(String(backend.readSmall(modsPath)!!.bytes).contains("\"ignored\":[\"b\"]"))
        } finally {
            s5.stop(finalSync = false)
        }
    }

    @Test
    fun `a host without permission adds no mods to the world and does not rewrite its list`() {
        val worldDir = createTinyWorld(tmp.resolve("world"))
        val now = 1_000_000L
        val backend = LocalFolderBackend(tmp.resolve("cloud"), clock = { now })
        val modsPath = "worlds/$cloudId/mods.json"
        fun session(events: LinkedBlockingQueue<HostEvent>, vararg mods: String, worldMods: dev.permalan.mods.WorldMods? = null) =
            newSession(backend, tmp.resolve("cache"), worldDir, events, mods.toList(), mayChangeMods = false, worldMods = worldMods) { now }

        backend.writeIfMatch(modsPath, ModList.toJson(listOf("a@1")), null)
        val refused = LinkedBlockingQueue<HostEvent>()
        assertFalse(session(refused, "a@1", "extra@1", "zoom@1").start())
        assertEquals(listOf("extra"), assertIs<HostEvent.ModsNotAllowed>(awaitNonProgressEvent(refused)).ids)
        assertEquals(LeaseState.IDLE, LeaseJson.fromJson(backend.readSmall("worlds/$cloudId/lease.json")!!.bytes).state)

        // A mod that leaves nothing in the world is their own business, but the world's list stays as it was.
        val allowed = session(LinkedBlockingQueue(), "a@1", "zoom@1")
        try {
            assertTrue(allowed.start())
            assertEquals(listOf("a@1"), ModList.fromJson(backend.readSmall(modsPath)!!.bytes))
        } finally {
            allowed.stop(finalSync = false)
        }

        // Adding the mod to mods.json by hand does not help: the signed list decides.
        val mod = dev.hopline.mods.SharedMod(listOf("a"), "A", "1", "a.jar", 1, "0".repeat(128), "0".repeat(40))
        val signed = dev.permalan.mods.WorldMods(backend, cloudId, tmp.resolve("seen.json"), dev.permalan.mods.NamesAuthority("ana", setOf("ana")))
        assertNotNull(signed.publish(dev.hopline.mods.SharedModList("1.21.1", "fabric", "0.16", listOf(mod))))
        backend.writeIfMatch(modsPath, ModList.toJson(listOf("a@1", "extra@1")), backend.readSmall(modsPath)!!.etag)
        val forged = LinkedBlockingQueue<HostEvent>()
        assertFalse(session(forged, "a@1", "extra@1", worldMods = signed).start())
        assertEquals(listOf("extra"), assertIs<HostEvent.ModsNotAllowed>(awaitNonProgressEvent(forged)).ids)
    }
}
