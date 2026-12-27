// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import dev.permalan.config.CloudAccount
import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StopPermanenceTest {

    @TempDir
    lateinit var tmp: Path

    private val selfId = "self-id"
    private val alice = Holder("alice-id", "Alice")
    private val leaseHead = "worlds/w/manifests/1.json"

    private fun sampleLease(
        holder: Holder? = alice,
        state: LeaseState = LeaseState.HOSTING,
        head: String? = leaseHead,
    ) = Lease(
        epoch = 1L,
        head = head,
        holder = holder,
        state = state,
        handoffTo = null,
        transports = emptyList(),
        heartbeatMillis = 1_000L,
        modsHash = "mods",
        mcVersion = "1.21.1",
    )

    @Test
    fun `hosting here is always HostingHere`() {
        assertEquals(
            StopPermanence.Availability.HostingHere,
            StopPermanence.availability(LeaseStatus.Absent, selfId, hostingHere = true),
        )
        assertEquals(
            StopPermanence.Availability.HostingHere,
            StopPermanence.availability(LeaseStatus.Alive(sampleLease(holder = alice)), selfId, hostingHere = true),
        )
    }

    @Test
    fun `alive lease held by another player is HostedBy their name`() {
        assertEquals(
            StopPermanence.Availability.HostedBy("Alice"),
            StopPermanence.availability(LeaseStatus.Alive(sampleLease(holder = alice)), selfId, false),
        )
        assertEquals(
            StopPermanence.Availability.HostedBy("Alice"),
            StopPermanence.availability(
                LeaseStatus.Alive(sampleLease(holder = alice, state = LeaseState.STARTING)),
                selfId,
                false,
            ),
        )
        assertEquals(
            StopPermanence.Availability.HostedBy("?"),
            StopPermanence.availability(LeaseStatus.Alive(sampleLease(holder = null)), selfId, false),
        )
    }

    @Test
    fun `alive lease held by this PC is HostingHere`() {
        assertEquals(
            StopPermanence.Availability.HostingHere,
            StopPermanence.availability(
                LeaseStatus.Alive(sampleLease(holder = Holder(selfId, "Self"))),
                selfId,
                false,
            ),
        )
    }

    @Test
    fun `handoff in progress blocks stopping`() {
        assertEquals(
            StopPermanence.Availability.HandoffInProgress,
            StopPermanence.availability(
                LeaseStatus.Alive(sampleLease(state = LeaseState.HANDOFF)),
                selfId,
                false,
            ),
        )
        assertEquals(
            StopPermanence.Availability.HandoffInProgress,
            StopPermanence.availability(
                LeaseStatus.Handoff(sampleLease(state = LeaseState.HANDOFF)),
                selfId,
                false,
            ),
        )
    }

    @Test
    fun `expired absent and idle leases allow stopping with the cloud head`() {
        assertEquals(
            StopPermanence.Availability.Ok(leaseHead),
            StopPermanence.availability(LeaseStatus.Expired(sampleLease()), selfId, false),
        )
        assertEquals(
            StopPermanence.Availability.Ok(null),
            StopPermanence.availability(LeaseStatus.Absent, selfId, false),
        )
        assertEquals(
            StopPermanence.Availability.Ok(leaseHead),
            StopPermanence.availability(
                LeaseStatus.Idle(sampleLease(state = LeaseState.IDLE)),
                selfId,
                false,
            ),
        )
    }

    @Test
    fun `a deleted world is free and has nothing to download`() {
        val gone = sampleLease(state = LeaseState.IDLE, head = StopPermanence.deletedHead("w"))
        assertEquals(StopPermanence.Availability.Ok(null), StopPermanence.availability(LeaseStatus.Idle(gone), selfId, false))
        assertEquals(StopPermanence.Availability.Ok(null), StopPermanence.availability(LeaseStatus.Expired(gone), selfId, false))
        assertTrue(StopPermanence.isDeleted(gone.head))
        assertTrue(!StopPermanence.isDeleted(leaseHead) && !StopPermanence.isDeleted(null))
    }

    @Test
    fun `freshness compares cloud and local heads`() {
        assertEquals(
            StopPermanence.Freshness.NO_CLOUD_COPY,
            StopPermanence.freshness(null, leaseHead),
        )
        assertEquals(StopPermanence.Freshness.NO_CLOUD_COPY, StopPermanence.freshness(null, null))
        assertEquals(StopPermanence.Freshness.UP_TO_DATE, StopPermanence.freshness(leaseHead, leaseHead))
        assertEquals(
            StopPermanence.Freshness.CLOUD_NEWER,
            StopPermanence.freshness(leaseHead, "worlds/w/manifests/2.json"),
        )
        assertEquals(StopPermanence.Freshness.CLOUD_NEWER, StopPermanence.freshness(leaseHead, null))
    }

    @Test
    fun `localHead reads state json in the world cache`() {
        assertNull(StopPermanence.localHead(tmp.resolve("missing")))
        val cache = tmp.resolve("cache")
        Files.createDirectories(cache)
        Files.writeString(cache.resolve("state.json"), "{\"lastHead\":\"worlds/w/manifests/3.json\"}")
        assertEquals("worlds/w/manifests/3.json", StopPermanence.localHead(cache))
        Files.writeString(cache.resolve("state.json"), "{not json")
        assertNull(StopPermanence.localHead(cache))
    }

    private class RecordingBackend(private val delegate: StorageBackend) : StorageBackend by delegate {
        val deleted = mutableListOf<String>()

        override fun delete(path: String) {
            deleted.add(path)
            delegate.delete(path)
        }
    }

    private fun put(backend: StorageBackend, path: String) {
        backend.writeIfMatch(path, "x".toByteArray(), null)
    }

    @Test
    fun `deleteCloudCopy removes only that world and leaves its lease`() {
        val local = LocalFolderBackend(tmp.resolve("cloud"))
        val backend = RecordingBackend(local)
        put(backend, "worlds/abc/lease.json")
        put(backend, "worlds/abc/manifests/1.json")
        put(backend, "worlds/abc/packs/pack-1")
        put(backend, "worlds/other/manifests/1.json")
        put(backend, "worlds/abc2/lease.json")

        assertEquals(2, StopPermanence.deleteCloudCopy(backend, "abc"))

        assertEquals(2, backend.deleted.size)
        assertEquals(listOf("worlds/abc/lease.json"), local.list("worlds/abc/").map { it.path })
        assertNotNull(local.readSmall("worlds/other/manifests/1.json"))
        assertNotNull(local.readSmall("worlds/abc2/lease.json"))
    }

    @Test
    fun `deleteCloudCopy rejects a cloud id that is not one safe path segment`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))
        put(backend, "worlds/other/lease.json")
        assertFailsWith<IllegalArgumentException> { StopPermanence.deleteCloudCopy(backend, "../x") }
        assertFailsWith<IllegalArgumentException> { StopPermanence.deleteCloudCopy(backend, "a/b") }
        assertFailsWith<IllegalArgumentException> { StopPermanence.deleteCloudCopy(backend, "") }
        assertNotNull(backend.readSmall("worlds/other/lease.json"))
    }

    private val cloud = "0a1b2c3d-1111-2222-3333-444455556666"

    private fun account(provider: String = "dropbox", appKey: String = "key", fromInvite: Boolean = false) =
        CloudAccount("id", provider, appKey, "tok", "label", 0L, fromInvite)

    @Test
    fun `only the PC that created the world may delete its cloud copy`() {
        assertEquals(true, StopPermanence.mayDeleteCloud(account(), "My World", cloud))
        assertEquals(true, StopPermanence.mayDeleteCloud(account("gboxes", "c:index"), "My World", cloud))
        assertEquals(false, StopPermanence.mayDeleteCloud(null, "My World", cloud))
        assertEquals(false, StopPermanence.mayDeleteCloud(account(fromInvite = true), "My World", cloud))
        assertEquals(false, StopPermanence.mayDeleteCloud(account("gboxes", "m:index"), "My World", cloud))
    }

    @Test
    fun `a joined world is recognised even if its account was saved as one's own`() {
        // What versions up to 1.3.7 left behind on a guest's PC after the world moved to another cloud.
        val joined = StopPermanence.downloadedLevelId("My_World", cloud)
        assertEquals("PermaLAN-My_World-0a1b2c3d", joined)
        assertEquals(false, StopPermanence.mayDeleteCloud(account(), joined, cloud))
        assertEquals(false, StopPermanence.mayDeleteCloud(account(), "$joined-2", cloud))
    }

    @Test
    fun `a downloaded world made permanent again belongs to whoever did it`() {
        val oldFolder = StopPermanence.downloadedLevelId("My_World", "ffffffff-1111-2222-3333-444455556666")
        assertEquals(true, StopPermanence.mayDeleteCloud(account(), oldFolder, cloud))
    }
}
