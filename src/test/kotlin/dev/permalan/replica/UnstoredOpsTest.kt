// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.TreeMap
import kotlin.test.Test
import kotlin.test.assertEquals

class UnstoredOpsTest {
    private val section = SectionKey("region", 3, 4, 5)
    private val column = ColumnKey("region", 3, 5)

    /** Only the positions matter here, and block states would need the whole game. */
    @Suppress("UNCHECKED_CAST")
    private fun ops(vararg at: Int) = mapOf(section to TreeMap<Int, Any?>().apply { at.forEach { put(it, null) } } as SectionOps)

    private fun ReplicaLog.positions() = unstoredOps(section).keys.toList()

    @Test
    fun `a stored chunk outdates the changes before it but not those of the same round`() {
        val log = ReplicaLog().apply { start(null) }
        log.nextRound(); log.ops(ops(1))
        log.nextRound(); log.ops(ops(2))
        assertEquals(listOf(1, 2), log.positions())
        log.stored(column) // may have been written before the change at 2
        assertEquals(listOf(2), log.positions())
        log.nextRound(); log.stored(column)
        assertEquals(emptyList(), log.positions())
        log.ops(ops(7)); log.stored(ColumnKey("region", 0, 0))
        assertEquals(listOf(7), log.positions())
    }

    @Test
    fun `a chunk that is stored late does not have what has changed since it was taken`() {
        val log = ReplicaLog().apply { start(null) }
        log.nextRound(10); log.ops(ops(1))
        log.nextRound(20); log.ops(ops(2))
        log.nextRound(30); log.ops(ops(3))
        log.stored(column, 15)
        assertEquals(listOf(2, 3), log.positions())
        log.stored(column, 31)
        assertEquals(emptyList(), log.positions())
    }
}
