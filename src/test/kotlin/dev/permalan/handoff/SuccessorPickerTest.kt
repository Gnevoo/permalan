// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SuccessorPickerTest {

    private val hash = "abc123"

    private fun report(
        freeHeapMb: Int = 4096,
        direct: Boolean = true,
        cores: Int = 8,
        modsHash: String = hash,
        cloudAccess: Boolean = true,
        protocol: Int = PeerReport.PROTOCOL,
    ) = PeerReport(protocol, modsHash, cloudAccess, 8192, freeHeapMb, cores, direct)

    private fun cand(
        name: String,
        ping: Int = 50,
        connectedMs: Long = 0,
        rep: PeerReport? = report(),
    ) = Candidate(name, ping, connectedMs, rep)

    // --- eligible ---

    @Test
    fun `eligible accepts a matching report`() {
        assertTrue(SuccessorPicker.eligible(cand("Alice"), hash))
    }

    @Test
    fun `null report is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = null), hash))
    }

    @Test
    fun `wrong protocol is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = report(protocol = 99)), hash))
    }

    @Test
    fun `missing cloud access is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = report(cloudAccess = false)), hash))
    }

    @Test
    fun `a mod with its own chunk storage is not eligible`() {
        val alice = cand("Alice", rep = report().copy(noCopies = true))
        assertEquals(Obstacle.CHUNKS, SuccessorPicker.obstacle(alice, hash))
    }

    @Test
    fun `empty modsHash is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = report(modsHash = "")), hash))
    }

    @Test
    fun `different modsHash is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = report(modsHash = "other")), hash))
    }

    @Test
    fun `free heap below the minimum is not eligible`() {
        assertFalse(SuccessorPicker.eligible(cand("Alice", rep = report(freeHeapMb = 1023)), hash))
        assertTrue(SuccessorPicker.eligible(cand("Alice", rep = report(freeHeapMb = 1024)), hash))
    }

    // --- score ---

    @Test
    fun `perfect conditions score 100`() {
        val perfect = cand("Alice", ping = 0, connectedMs = 1_800_000, rep = report(freeHeapMb = 4096, cores = 8))
        assertEquals(100, SuccessorPicker.score(perfect))
    }

    @Test
    fun `null report scores 0`() {
        assertEquals(0, SuccessorPicker.score(cand("Alice", rep = null)))
    }

    @Test
    fun `negative ping counts as 250`() {
        assertEquals(SuccessorPicker.score(cand("A", ping = 250)), SuccessorPicker.score(cand("A", ping = -1)))
    }

    @Test
    fun `heap and core terms clamp above the reference values`() {
        val over = cand("A", ping = 250, connectedMs = 10_000_000, rep = report(freeHeapMb = 8192, cores = 16))
        assertEquals(65, SuccessorPicker.score(over))
    }

    // --- priority ---

    @Test
    fun `priority candidates win immediately in list order`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice")
        val b = cand("Bob")
        assertEquals(Choice("Bob", Reason.PRIORITY, SuccessorPicker.score(b)), picker.update(0, listOf(a, b), listOf("Bob", "Alice")))
        assertEquals(Choice("Alice", Reason.PRIORITY, SuccessorPicker.score(a)), picker.update(1, listOf(a, b), listOf("Alice")))
    }

    @Test
    fun `priority matching trims and ignores case`() {
        val picker = SuccessorPicker(hash)
        val choice = picker.update(0, listOf(cand("Alice"), cand("Bob")), listOf("  aLiCe "))
        assertEquals(Choice("Alice", Reason.PRIORITY, SuccessorPicker.score(cand("Alice"))), choice)
    }

    @Test
    fun `priority skips names that are absent or not eligible`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice")
        val b = cand("Bob")
        val ineligible = cand("Charlie", rep = report(cloudAccess = false))
        assertEquals(Choice("Bob", Reason.PRIORITY, SuccessorPicker.score(b)), picker.update(0, listOf(a, b, ineligible), listOf("Charlie", "Bob", "Dave")))
    }

    // --- best ---

    @Test
    fun `highest score wins when no priority matches`() {
        val picker = SuccessorPicker(hash)
        val weak = cand("Alice", ping = 250, rep = report(direct = false, freeHeapMb = 1024, cores = 1))
        val strong = cand("Bob", ping = 0, connectedMs = 1_800_000)
        assertEquals(Choice("Bob", Reason.BEST, SuccessorPicker.score(strong)), picker.update(0, listOf(weak, strong), listOf("Nobody")))
    }

    @Test
    fun `score ties go to the longest connection time`() {
        val picker = SuccessorPicker(hash)
        val fresh = cand("Alice", ping = 50, connectedMs = 0)
        val veteran = cand("Bob", ping = 125, connectedMs = 1_800_000)
        assertEquals(83, SuccessorPicker.score(fresh))
        assertEquals(SuccessorPicker.score(fresh), SuccessorPicker.score(veteran))
        assertEquals(Choice("Bob", Reason.BEST, SuccessorPicker.score(veteran)), picker.update(0, listOf(fresh, veteran), emptyList()))
    }

    @Test
    fun `full ties go to the alphabetically first name ignoring case`() {
        val picker = SuccessorPicker(hash)
        val bob = cand("bob", ping = 0)
        val alice = cand("Alice", ping = 0)
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(alice)), picker.update(0, listOf(bob, alice), emptyList()))
    }

    // --- hysteresis ---

    @Test
    fun `hysteresis keeps the previous choice for 59 s and switches at 60 s`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(0, listOf(a), emptyList()))
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(0, listOf(a, b), emptyList()))
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(59_000, listOf(a, b), emptyList()))
        assertEquals(Choice("Bob", Reason.BEST, SuccessorPicker.score(b)), picker.update(60_000, listOf(a, b), emptyList()))
    }

    @Test
    fun `advantage below the margin never switches`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 90)
        picker.update(0, listOf(a), emptyList())
        for (t in 1..10) {
            assertEquals("Alice", picker.update(t * 60_000L, listOf(a, b), emptyList())?.name)
        }
    }

    @Test
    fun `interrupted advantage restarts the switch timer`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        val bWeak = cand("Bob", ping = 250, rep = report(direct = false))
        assertEquals("Alice", picker.update(0, listOf(a), emptyList())?.name)
        assertEquals("Alice", picker.update(0, listOf(a, b), emptyList())?.name)
        assertEquals("Alice", picker.update(30_000, listOf(a, b), emptyList())?.name)
        assertEquals("Alice", picker.update(31_000, listOf(a, bWeak), emptyList())?.name)
        assertEquals("Alice", picker.update(50_000, listOf(a, b), emptyList())?.name)
        assertEquals("Alice", picker.update(109_000, listOf(a, b), emptyList())?.name)
        assertEquals("Bob", picker.update(110_000, listOf(a, b), emptyList())?.name)
    }

    @Test
    fun `changing challenger restarts the switch timer`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        val c = cand("Cara", ping = 0, connectedMs = 1_800_000)
        assertEquals("Alice", picker.update(0, listOf(a), emptyList())?.name)
        assertEquals("Alice", picker.update(0, listOf(a, b), emptyList())?.name)
        assertEquals("Alice", picker.update(30_000, listOf(a, b), emptyList())?.name)
        assertEquals("Alice", picker.update(31_000, listOf(a, b, c), emptyList())?.name)
        assertEquals("Alice", picker.update(90_000, listOf(a, b, c), emptyList())?.name)
        assertEquals(Choice("Cara", Reason.BEST, SuccessorPicker.score(c)), picker.update(91_000, listOf(a, b, c), emptyList()))
    }

    @Test
    fun `returned score is always the current score of the returned candidate`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        picker.update(0, listOf(a), emptyList())
        val aDegraded = cand("Alice", ping = 100, rep = report(freeHeapMb = 2048))
        val choice = picker.update(1, listOf(aDegraded, cand("Bob", ping = 0)), emptyList())
        assertEquals(SuccessorPicker.score(aDegraded), choice?.score)
    }

    @Test
    fun `previous choice leaving is replaced immediately`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        picker.update(0, listOf(a), emptyList())
        assertEquals(Choice("Bob", Reason.BEST, SuccessorPicker.score(b)), picker.update(1, listOf(b), emptyList()))
    }

    @Test
    fun `previous choice becoming ineligible is replaced immediately`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        picker.update(0, listOf(a), emptyList())
        val aIneligible = cand("Alice", ping = 100, rep = report(cloudAccess = false))
        assertEquals("Bob", picker.update(1, listOf(aIneligible, b), emptyList())?.name)
    }

    // --- rule 5 ---

    @Test
    fun `former priority pick stays with reason BEST under hysteresis`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 0)
        assertEquals(Choice("Alice", Reason.PRIORITY, SuccessorPicker.score(a)), picker.update(0, listOf(a), listOf("Alice")))
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(0, listOf(a, b), emptyList()))
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(59_000, listOf(a, b), emptyList()))
        assertEquals("Bob", picker.update(60_000, listOf(a, b), emptyList())?.name)
    }

    @Test
    fun `former priority pick without a challenger keeps reason BEST`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 90)
        assertEquals(Choice("Alice", Reason.PRIORITY, SuccessorPicker.score(a)), picker.update(0, listOf(a), listOf("Alice")))
        assertEquals(Choice("Alice", Reason.BEST, SuccessorPicker.score(a)), picker.update(1, listOf(a, b), emptyList()))
    }

    // --- empty input ---

    @Test
    fun `no eligible candidates returns null and forgets state`() {
        val picker = SuccessorPicker(hash)
        val a = cand("Alice", ping = 100)
        val b = cand("Bob", ping = 90)
        assertEquals("Alice", picker.update(0, listOf(a), emptyList())?.name)
        assertNull(picker.update(1, emptyList(), emptyList()))
        assertNull(picker.update(1, listOf(cand("Dave", rep = null)), emptyList()))
        assertEquals("Bob", picker.update(2, listOf(a, b), emptyList())?.name)
    }
}
