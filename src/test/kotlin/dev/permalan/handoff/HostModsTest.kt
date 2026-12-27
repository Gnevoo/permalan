// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostModsTest {
    private val host = listOf("java@21", "minecraft@1.21.1", "cobblemon@1.6", "voicechat@2.6.28", "somelib@1", "fabric-api@0.116", "fabric-networking@4")

    private fun compare(guest: List<String>, guestMinor: Set<String> = emptySet(), hostMinor: Set<String> = setOf("somelib")) =
        HostMods.compare(host, hostMinor, HostMods.encode(guest, guestMinor))!!

    @Test
    fun `another Java, loader module or part of a mod is the same`() {
        val m = compare(listOf("java@21.0.5", "minecraft@1.21.1", "cobblemon@1.6", "voicechat@2.6.28", "fabric-api@0.116", "fabric-other@1"))
        assertEquals(HostMods(emptyList(), emptyList(), emptyList()), m)
    }

    @Test
    fun `another version fits and is named`() {
        val m = compare(listOf("cobblemon@1.6", "voicechat@2.6.27", "fabric-api@0.116"))
        assertTrue(m.fits)
        assertEquals(listOf("voicechat"), m.changed.map { it.id })
        assertEquals("2.6.28" to "2.6.27", m.changed[0].run { cloudVersion to localVersion })
    }

    @Test
    fun `a missing mod does not fit`() {
        val m = compare(listOf("voicechat@2.6.28", "fabric-api@0.116"))
        assertFalse(m.fits)
        assertEquals(listOf("cobblemon"), m.missing)
    }

    @Test
    fun `one more mod does not fit unless it is client-only or part of another`() {
        val same = listOf("cobblemon@1.6", "voicechat@2.6.28", "fabric-api@0.116")
        assertEquals(listOf("create"), compare(same + "create@6").extra)
        assertTrue(compare(same + "minimap@1", guestMinor = setOf("minimap")).fits)
    }

    @Test
    fun `a mod the host has on its own may be part of another at the guest`() {
        assertTrue(compare(listOf("cobblemon@1.6", "voicechat@2.6.28", "fabric-api@0.116"), guestMinor = setOf("voicechat")).fits)
    }

    @Test
    fun `libraries are not compared and an ignored mod does not matter`() {
        val m = compare(listOf("voicechat@2.6.28", "fabric-api@0.117", "architectury@13", "create@6"))
        assertEquals(HostMods(listOf("cobblemon"), listOf("create"), emptyList()), m)
        assertEquals(HostMods(emptyList(), emptyList(), emptyList()), m.without(setOf("cobblemon", "create")))
    }

    @Test
    fun `garbage is not a list`() {
        assertNull(HostMods.compare(host, emptySet(), byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `mods that fit are enough without the same hash`() {
        val report = PeerReport(PeerReport.PROTOCOL, "theirs", true, 8192, 4096, 8, true)
        val fits = HostMods(emptyList(), emptyList(), emptyList())
        assertNull(SuccessorPicker.obstacle(Candidate("A", 50, 0, report, fits), "ours"))
        assertEquals(Obstacle.MODS, SuccessorPicker.obstacle(Candidate("A", 50, 0, report, fits.copy(missing = listOf("x"))), "ours"))
        assertEquals(Obstacle.MODS, SuccessorPicker.obstacle(Candidate("A", 50, 0, report), "ours"))
        assertEquals(Obstacle.MEMORY, SuccessorPicker.obstacle(Candidate("A", 50, 0, report.copy(freeHeapMb = 100), fits), "ours"))
        assertEquals(Obstacle.NO_REPORT, SuccessorPicker.obstacle(Candidate("A", 50, 0, null), "ours"))
    }
}
