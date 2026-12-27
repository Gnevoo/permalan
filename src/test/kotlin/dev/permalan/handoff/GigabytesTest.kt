// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GigabytesTest {
    private val before = Locale.getDefault()
    private val gb = 1L shl 30

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ROOT)

    @AfterTest
    fun back() = Locale.setDefault(before)

    @Test
    fun `whole sizes stay as they are`() {
        assertEquals("3.0", Gigabytes.atMost(3 * gb))
        assertEquals("3.0", Gigabytes.atLeast(3 * gb))
        assertEquals("0.0", Gigabytes.atMost(0))
    }

    @Test
    fun `what there is never reads like enough`() {
        for (needed in listOf(gb, 1_600L shl 20, 3 * gb, 3 * gb + 1, 15 * gb, 15 * gb + 12_345)) {
            for (missing in listOf(1L, 4_096L, 1L shl 20, 100L shl 20)) {
                val free = Gigabytes.atMost(needed - missing)
                val wanted = Gigabytes.atLeast(needed)
                assertTrue(free.toDouble() < wanted.toDouble(), "$free of $wanted")
            }
        }
    }
}
