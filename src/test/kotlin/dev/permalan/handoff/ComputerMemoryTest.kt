// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComputerMemoryTest {
    @Test
    fun `memory that Linux only uses for files counts as free`() {
        val lines = listOf("MemTotal:       16142300 kB", "MemFree:          118784 kB", "MemAvailable:    2048000 kB")
        assertEquals(2_048_000L * 1024, ComputerMemory.available(lines))
    }

    @Test
    fun `knows something about this computer`() = assertTrue(ComputerMemory.free > 0)
}
