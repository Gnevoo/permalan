// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import dev.permalan.lease.Holder
import dev.permalan.lease.Lease
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.permalan.lease.Transport
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class JoinPlannerTest {

    private val selfId = "self-id"
    private val self = Holder(selfId, "Self")
    private val alice = Holder("alice-id", "Alice")
    private val bob = Holder("bob-id", "Bob")

    private fun sampleLease(
        holder: Holder? = alice,
        state: LeaseState = LeaseState.HOSTING,
        handoffTo: Holder? = null,
        transports: List<Transport> = emptyList(),
        hostingSinceMillis: Long? = null,
        startPhase: String? = null,
        startProgress: Int? = null,
    ) = Lease(
        epoch = 1L,
        head = "worlds/w/manifests/1.json",
        holder = holder,
        state = state,
        handoffTo = handoffTo,
        transports = transports,
        heartbeatMillis = 1_000L,
        modsHash = "mods",
        mcVersion = "1.21.1",
        hostingSinceMillis = hostingSinceMillis,
        startPhase = startPhase,
        startProgress = startProgress,
    )

    @Test
    fun `absent idle and expired produce Host`() {
        assertEquals(JoinDecision.Host, JoinPlanner.decide(LeaseStatus.Absent, self))
        assertEquals(
            JoinDecision.Host,
            JoinPlanner.decide(LeaseStatus.Idle(sampleLease(state = LeaseState.IDLE)), self),
        )
        assertEquals(
            JoinDecision.Host,
            JoinPlanner.decide(LeaseStatus.Expired(sampleLease()), self),
        )
    }

    @Test
    fun `handoff produces WaitHandoff with target name`() {
        val withTarget = JoinPlanner.decide(
            LeaseStatus.Handoff(sampleLease(state = LeaseState.HANDOFF, handoffTo = bob)),
            self,
        )
        val decision = assertIs<JoinDecision.WaitHandoff>(withTarget)
        assertEquals("Bob", decision.toName)

        val withoutTarget = JoinPlanner.decide(
            LeaseStatus.Handoff(sampleLease(state = LeaseState.HANDOFF, handoffTo = null)),
            self,
        )
        val nullDecision = assertIs<JoinDecision.WaitHandoff>(withoutTarget)
        assertNull(nullDecision.toName)
    }

    @Test
    fun `alive hosted by self produces HostedBySelf`() {
        val lease = sampleLease(holder = Holder(selfId, "Self"))
        val decision = JoinPlanner.decide(LeaseStatus.Alive(lease), self)
        val hostedBySelf = assertIs<JoinDecision.HostedBySelf>(decision)
        assertEquals(lease, hostedBySelf.lease)
    }

    @Test
    fun `a host that is closing makes joiners wait even with transports`() {
        val lease = sampleLease(
            holder = alice,
            transports = listOf(Transport("p2p", "p2p-peer-1")),
            startPhase = "closing",
            startProgress = 30,
        )
        val wait = assertIs<JoinDecision.WaitHost>(JoinPlanner.decide(LeaseStatus.Alive(lease), self))
        assertEquals("Alice", wait.holderName)
        assertEquals("closing", wait.startPhase)
        assertEquals(30, wait.startProgress)
    }

    @Test
    fun `alive hosted by other produces Connect with ordered transports`() {
        val transports = listOf(
            Transport("lan", "192.168.1.5:25565"),
            Transport("custom2", "foo"),
            Transport("p2p", "p2p-peer-1"),
            Transport("tailscale", "100.64.0.1:25565"),
            Transport("upnp", "1.2.3.4:25565"),
        )
        val lease = sampleLease(holder = alice, transports = transports)
        val decision = JoinPlanner.decide(LeaseStatus.Alive(lease), self)
        val connect = assertIs<JoinDecision.Connect>(decision)
        assertEquals("Alice", connect.holderName)
        assertEquals(
            listOf(
                Transport("p2p", "p2p-peer-1"),
                Transport("upnp", "1.2.3.4:25565"),
                Transport("tailscale", "100.64.0.1:25565"),
                Transport("lan", "192.168.1.5:25565"),
            ),
            connect.transports,
        )
    }

    @Test
    fun `unknown transport type in an old lease is ignored`() {
        val lease = sampleLease(
            holder = alice,
            transports = listOf(
                Transport("oldtunnel", "abc.example.net"),
                Transport("p2p", "p2p-peer-1"),
                Transport("lan", "192.168.1.5:25565"),
            ),
        )
        val connect = assertIs<JoinDecision.Connect>(JoinPlanner.decide(LeaseStatus.Alive(lease), self))
        assertEquals(
            listOf(Transport("p2p", "p2p-peer-1"), Transport("lan", "192.168.1.5:25565")),
            connect.transports,
        )
    }

    @Test
    fun `lease with only a unknown transport type is treated as having no routes`() {
        val lease = sampleLease(holder = alice, transports = listOf(Transport("oldtunnel", "abc.example.net")))
        assertIs<JoinDecision.WaitHost>(JoinPlanner.decide(LeaseStatus.Alive(lease), self))
    }

    @Test
    fun `order preserves relative order for equal and unknown transport types`() {
        val input = listOf(
            Transport("unknown-a", "a"),
            Transport("lan", "192.168.1.2:25565"),
            Transport("unknown-b", "b"),
            Transport("lan", "10.0.0.2:25565"),
            Transport("p2p", "p2p-1"),
            Transport("unknown-a", "c"),
        )
        assertEquals(
            listOf(
                Transport("p2p", "p2p-1"),
                Transport("lan", "192.168.1.2:25565"),
                Transport("lan", "10.0.0.2:25565"),
                Transport("unknown-a", "a"),
                Transport("unknown-b", "b"),
                Transport("unknown-a", "c"),
            ),
            JoinPlanner.order(input),
        )
    }

    @Test
    fun `alive STARTING produces WaitHost and self still HostedBySelf`() {
        val withTransports = JoinPlanner.decide(
            LeaseStatus.Alive(
                sampleLease(
                    holder = alice,
                    state = LeaseState.STARTING,
                    transports = listOf(Transport("upnp", "1.2.3.4:25565")),
                ),
            ),
            self,
        )
        val decision = assertIs<JoinDecision.WaitHost>(withTransports)
        assertEquals("Alice", decision.holderName)

        val withoutTransports = assertIs<JoinDecision.WaitHost>(
            JoinPlanner.decide(
                LeaseStatus.Alive(sampleLease(holder = alice, state = LeaseState.STARTING)),
                self,
            ),
        )
        assertEquals("Alice", withoutTransports.holderName)

        val ownLease = sampleLease(holder = Holder(selfId, "Self"), state = LeaseState.STARTING)
        assertIs<JoinDecision.HostedBySelf>(JoinPlanner.decide(LeaseStatus.Alive(ownLease), self))
    }

    @Test
    fun `alive HOSTING without transports produces WaitHost`() {
        val decision = assertIs<JoinDecision.WaitHost>(
            JoinPlanner.decide(
                LeaseStatus.Alive(sampleLease(holder = bob, state = LeaseState.HOSTING)),
                self,
            ),
        )
        assertEquals("Bob", decision.holderName)
    }

    @Test
    fun `HOSTING with a direct transport connects immediately even when hostingSince is recent`() {
        val since = 10_000_000L
        for (direct in listOf("lan", "tailscale", "upnp")) {
            val decision = assertIs<JoinDecision.Connect>(
                JoinPlanner.decide(
                    LeaseStatus.Alive(
                        sampleLease(
                            holder = bob,
                            transports = listOf(Transport(direct, "192.168.1.5:25565")),
                            hostingSinceMillis = since,
                        ),
                    ),
                    self,
                    nowMillis = since + 1_000L,
                ),
                "expected Connect for direct transport $direct",
            )
            assertEquals("Bob", decision.holderName)
            assertEquals(listOf(Transport(direct, "192.168.1.5:25565")), decision.transports)
        }
    }

    @Test
    fun `HOSTING with only an indirect non-p2p transport and recent hostingSince waits for p2p`() {
        val since = 10_000_000L
        val decision = assertIs<JoinDecision.WaitHost>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(
                        holder = bob,
                        transports = listOf(Transport("custom2", "foo")),
                        hostingSinceMillis = since,
                    ),
                ),
                self,
                nowMillis = since + 5_000L,
            ),
        )
        assertEquals("Bob", decision.holderName)
    }

    @Test
    fun `WaitHost carries the lease startPhase and startProgress`() {
        val decision = assertIs<JoinDecision.WaitHost>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(
                        holder = bob,
                        state = LeaseState.STARTING,
                        startPhase = "downloading",
                        startProgress = 42,
                    ),
                ),
                self,
            ),
        )
        assertEquals("Bob", decision.holderName)
        assertEquals("downloading", decision.startPhase)
        assertEquals(42, decision.startProgress)

        val confirming = assertIs<JoinDecision.WaitHost>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(holder = bob, state = LeaseState.STARTING, startPhase = "confirming"),
                ),
                self,
            ),
        )
        assertEquals("confirming", confirming.startPhase)
        assertNull(confirming.startProgress)
    }

    @Test
    fun `HOSTING with only lan and old hostingSince connects`() {
        val since = 10_000_000L
        val decision = assertIs<JoinDecision.Connect>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(
                        holder = bob,
                        transports = listOf(Transport("lan", "192.168.1.5:25565")),
                        hostingSinceMillis = since,
                    ),
                ),
                self,
                nowMillis = since + 60_000L,
            ),
        )
        assertEquals("Bob", decision.holderName)
    }

    @Test
    fun `HOSTING with p2p connects even when hostingSince is recent`() {
        val since = 10_000_000L
        val decision = assertIs<JoinDecision.Connect>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(
                        holder = bob,
                        transports = listOf(Transport("lan", "192.168.1.5:25565"), Transport("p2p", "p2p-peer-1")),
                        hostingSinceMillis = since,
                    ),
                ),
                self,
                nowMillis = since + 1_000L,
            ),
        )
        assertEquals("Bob", decision.holderName)
    }

    @Test
    fun `HOSTING with null hostingSince connects immediately`() {
        val decision = assertIs<JoinDecision.Connect>(
            JoinPlanner.decide(
                LeaseStatus.Alive(
                    sampleLease(
                        holder = bob,
                        transports = listOf(Transport("lan", "192.168.1.5:25565")),
                    ),
                ),
                self,
                nowMillis = 10_000_000L,
            ),
        )
        assertEquals("Bob", decision.holderName)
    }

    @Test
    fun `expired STARTING produces Host`() {
        assertEquals(
            JoinDecision.Host,
            JoinPlanner.decide(
                LeaseStatus.Expired(sampleLease(holder = alice, state = LeaseState.STARTING)),
                self,
            ),
        )
    }

    @Test
    fun `a host with our id on another PC is not taken over`() {
        val here = Holder(selfId, "Alex", pc = "pc-friend")
        val host = Holder(selfId, "Alex", pc = "pc-host")
        val routes = listOf(Transport("p2p", "p2p-peer-1"))
        for (state in listOf(LeaseState.HOSTING, LeaseState.STARTING)) {
            val status = LeaseStatus.Alive(sampleLease(holder = host, state = state, transports = routes))
            assertEquals(JoinDecision.SameIdentity("Alex"), JoinPlanner.decide(status, here))
            assertIs<JoinDecision.HostedBySelf>(JoinPlanner.decide(status, host))
        }
        // A host with an older PermaLAN publishes no PC id
        val old = LeaseStatus.Alive(sampleLease(holder = Holder(selfId, "Alex"), transports = routes))
        assertIs<JoinDecision.SameIdentity>(JoinPlanner.decide(old, here))
    }

    @Test
    fun `moving to another PC waits for the upload and then hosts`() {
        val here = Holder(selfId, "Alex", pc = "laptop")
        val desktop = sampleLease(holder = Holder(selfId, "Alex", pc = "desktop"), startPhase = "closing")
        assertIs<JoinDecision.WaitHost>(JoinPlanner.decide(LeaseStatus.Alive(desktop), here))
        assertEquals(JoinDecision.Host, JoinPlanner.decide(LeaseStatus.Idle(desktop), here))
        assertEquals(JoinDecision.Host, JoinPlanner.decide(LeaseStatus.Expired(desktop), here))
    }
}
