// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gboxes.BoxedDriveBackend
import dev.permalan.cloud.gboxes.InMemoryBoxFiles
import dev.permalan.lease.AcquireResult
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorldDeletionTest {

    @TempDir
    lateinit var tmp: Path

    private var now = 1_000_000L
    private val me = Holder("my-id", "Me")
    private val alice = Holder("alice-id", "Alice")
    private val head = "worlds/w/manifests/7.json"
    private val local by lazy { LocalFolderBackend(tmp.resolve("cloud")) { now } }

    /** [before] sees every deletion before it happens, and can make it fail. */
    private inner class Watched(val before: (path: String, earlier: Int) -> Unit) : StorageBackend by local {
        val deleted = ArrayList<String>()
        var offline = false

        override fun delete(path: String) {
            before(path, deleted.size)
            local.delete(path)
            deleted.add(path)
        }

        override fun writeIfMatch(path: String, bytes: ByteArray, expectedEtag: String?): CasResult {
            if (offline) throw IOException("offline")
            return local.writeIfMatch(path, bytes, expectedEtag)
        }
    }

    private fun lease(holder: Holder, backend: StorageBackend = local) = LeaseManager(backend, "worlds/w/lease.json", holder)

    /** A world that Alice played last and has left. */
    private fun world(packs: Int = 3) {
        for (path in listOf("manifests/7.json", "mods.json") + (1..packs).map { "packs/p$it" }) put("worlds/w/$path")
        put("worlds/other/lease.json")
        val host = lease(alice)
        assertIs<AcquireResult.Acquired>(host.claimForStart("mods", "1.21.1"))
        assertTrue(host.commitHead(head))
        assertTrue(host.release())
    }

    private fun put(path: String) {
        local.writeIfMatch(path, "x".toByteArray(), null)
    }

    /** What is left when a world is gone: whoever looks for it learns that it has been deleted. */
    private fun assertOnlyTheMark() {
        assertEquals(listOf("worlds/w/lease.json"), local.list("worlds/w/").map { it.path })
        val left = assertIs<LeaseStatus.Idle>(lease(alice).status()).lease
        assertTrue(StopPermanence.isDeleted(left.head))
    }

    private fun WorldDeletion.delete() = deleteCloudCopy(false, "mods", "1.21.1")

    @Test
    fun `everything of the world goes and nothing of another one`() {
        world()
        val cloud = Watched { _, _ -> }
        val seen = ArrayList<Pair<Int, Int>>()
        val deletion = WorldDeletion(cloud, "w", me) { now }

        assertEquals(StopPermanence.Availability.Ok(head), deletion.availability(false))
        assertTrue(deletion.hasCloudCopy())
        assertEquals(StopPermanence.Availability.Ok(null), deletion.deleteCloudCopy(false, "mods", "1.21.1") { done, all -> seen.add(done to all) })

        assertOnlyTheMark()
        assertNotNull(local.readSmall("worlds/other/lease.json"))
        assertEquals((1..5).map { it to 5 }, seen)
        assertFalse(deletion.hasCloudCopy())
        assertEquals(StopPermanence.Availability.Ok(null), WorldDeletion(local, "w", me) { now }.availability(false))
    }

    @Test
    fun `a world somebody plays or that is open here is left alone`() {
        world()
        val cloud = Watched { _, _ -> }
        assertEquals(StopPermanence.Availability.HostingHere, WorldDeletion(cloud, "w", me) { now }.deleteCloudCopy(true, "mods", "1.21.1"))
        assertIs<AcquireResult.Acquired>(lease(alice).claimForStart("mods", "1.21.1"))
        assertEquals(StopPermanence.Availability.HostedBy("Alice"), WorldDeletion(cloud, "w", me) { now }.delete())
        assertTrue(cloud.deleted.isEmpty())
    }

    @Test
    fun `not even this player's own game on another computer, or a world on its way to them`() {
        world()
        assertIs<AcquireResult.Acquired>(lease(me).claimForStart("mods", "1.21.1"))
        assertEquals(StopPermanence.Availability.HostingHere, WorldDeletion(local, "w", me) { now }.delete())
        assertIs<AcquireResult.HeldBy>(lease(me).claimUnused(null, "mods", "1.21.1"))
        now += 121_000L
        val host = lease(alice)
        assertIs<AcquireResult.Acquired>(host.claimForStart("mods", "1.21.1"))
        assertTrue(host.release(handoffTo = me))
        assertIs<AcquireResult.HeldBy>(lease(me).claimUnused(null, "mods", "1.21.1"))
        assertEquals(StopPermanence.Availability.HandoffInProgress, WorldDeletion(local, "w", me) { now }.delete())
        assertEquals(6, local.list("worlds/w/").size)
    }

    @Test
    fun `while it is being deleted nobody can open it, however long it takes`() {
        world(packs = 12)
        val cloud = Watched { _, _ ->
            now += 25_000L
            assertIs<AcquireResult.HeldBy>(lease(alice).claimForStart("mods", "1.21.1"))
            assertTrue(StopPermanence.isDeleted(assertIs<LeaseStatus.Alive>(lease(alice).status()).lease.head))
        }
        WorldDeletion(cloud, "w", me) { now }.delete()
        assertOnlyTheMark()
    }

    @Test
    fun `a deletion that never began leaves the world as it was`() {
        world()
        val deletion = WorldDeletion(Watched { _, _ -> throw IOException("no permission") }, "w", me) { now }
        assertFailsWith<IOException> { deletion.delete() }
        assertEquals(head, assertIs<LeaseStatus.Idle>(lease(alice).status()).lease.head)
        assertEquals(6, local.list("worlds/w/").size)
    }

    @Test
    fun `what is left of a half deleted world cannot be played, and goes the next time`() {
        world()
        val deletion = WorldDeletion(Watched { _, earlier -> if (earlier == 2) throw IOException("offline") }, "w", me) { now }
        assertFailsWith<IOException> { deletion.delete() }
        assertTrue(StopPermanence.isDeleted(assertIs<LeaseStatus.Idle>(lease(alice).status()).lease.head))
        assertEquals(4, local.list("worlds/w/").size)

        val later = WorldDeletion(local, "w", me) { now }
        assertEquals(StopPermanence.Availability.Ok(null), later.availability(false))
        assertTrue(later.hasCloudCopy())
        later.delete()
        assertOnlyTheMark()
    }

    @Test
    fun `it can be tried again at once even if the world could not be given back`() {
        world()
        lateinit var cloud: Watched
        cloud = Watched { _, earlier ->
            if (earlier == 1 && !cloud.offline) {
                cloud.offline = true
                throw IOException("offline")
            }
        }
        val deletion = WorldDeletion(cloud, "w", me) { now }
        assertFailsWith<IOException> { deletion.delete() }
        assertIs<LeaseStatus.Alive>(lease(alice).status())
        cloud.offline = false
        // Another computer with the same account has to wait: it could be playing.
        assertEquals(StopPermanence.Availability.HostingHere, WorldDeletion(local, "w", me) { now }.availability(false))
        assertIs<StopPermanence.Availability.Ok>(deletion.delete())
        assertOnlyTheMark()
    }

    @Test
    fun `files without a lease are a copy too, and an empty folder is none`() {
        assertFalse(WorldDeletion(local, "w", me) { now }.hasCloudCopy())
        put("worlds/w2/lease.json")
        assertFalse(WorldDeletion(local, "w", me) { now }.hasCloudCopy())
        put("worlds/w/packs/p1")
        val deletion = WorldDeletion(local, "w", me) { now }
        assertTrue(deletion.hasCloudCopy())
        deletion.delete()
        assertOnlyTheMark()
        assertNotNull(local.readSmall("worlds/w2/lease.json"))
    }

    @Test
    fun `the folder with the boxes goes only when they are all empty`() {
        val files = InMemoryBoxFiles()
        val index = BoxWorld.loadIndex(files, BoxWorld.creatorKey(BoxWorld.create(files, "World", pool = 8)))
        val cloud = BoxedDriveBackend(files, index, isCreator = true, sleeper = {}, clock = { now })
        val mark = "worlds/w/lease.json"
        for (path in listOf(mark, "worlds/w/mods.json")) cloud.writeIfMatch(path, "x".toByteArray(), null)
        assertFalse(cloud.discard(mark))
        cloud.delete("worlds/w/mods.json")
        assertFalse(BoxedDriveBackend(files, index, isCreator = false, sleeper = {}, clock = { now }).discard(mark))
        assertTrue(cloud.discard(mark))
    }

    @Test
    fun `only the folder of one world is ever moved away`() {
        val saves = tmp.resolve("saves")
        assertEquals(saves.resolve("PermaLAN-World-1a2b3c4d").toAbsolutePath(), WorldDeletion.worldFolder(saves, "PermaLAN-World-1a2b3c4d"))
        for (bad in listOf("", " ", ".", "..", "../other", "a/b", "x/..")) {
            assertFailsWith<IllegalArgumentException>(bad) { WorldDeletion.worldFolder(saves, bad) }
        }
    }
}
