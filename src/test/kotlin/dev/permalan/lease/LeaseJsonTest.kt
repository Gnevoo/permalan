// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.lease

import kotlin.test.Test
import kotlin.test.assertEquals

class LeaseJsonTest {

    @Test
    fun roundTripEquality() {
        val leases = listOf(
            Lease(
                epoch = 1,
                head = null,
                holder = null,
                state = LeaseState.IDLE,
                handoffTo = null,
                transports = emptyList(),
                heartbeatMillis = 1_000_000L,
                modsHash = "abc123",
                mcVersion = "1.21.1",
            ),
            Lease(
                epoch = 7,
                head = "world-1/manifests/m-7.json",
                holder = Holder("id-a", "Alice"),
                state = LeaseState.HANDOFF,
                handoffTo = Holder("id-b", "Bob"),
                transports = listOf(
                    Transport("upnp", "1.2.3.4:5000"),
                    Transport("future-type", "https://example.invalid/tunnel"),
                    Transport("lan", "192.168.1.5:25565"),
                ),
                heartbeatMillis = 1_234_567_890_123L,
                modsHash = "deadbeef",
                mcVersion = "1.21.1",
                coordinator = "coord-9",
            ),
        )
        for (lease in leases) {
            val bytes = LeaseJson.toJson(lease)
            val back = LeaseJson.fromJson(bytes)
            assertEquals(lease, back)
            assertEquals(lease.holder, back.holder)
            assertEquals(lease.handoffTo, back.handoffTo)
            assertEquals(lease.transports, back.transports)
            assertEquals(lease.state, back.state)
            assertEquals(lease.epoch, back.epoch)
            assertEquals(lease.head, back.head)
            assertEquals(lease.coordinator, back.coordinator)
        }
    }
}
