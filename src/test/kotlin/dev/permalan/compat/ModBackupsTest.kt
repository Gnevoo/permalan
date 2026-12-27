// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModBackupsTest {
    @Test
    fun `a backup made elsewhere asks for a complete one here`() {
        assertTrue(ModBackups.needsFull("w 100 50", "w 200 50"))
        assertTrue(ModBackups.needsFull("w 100 50", "w-2 100 50"), "another folder has another chain of backups")
        assertTrue(ModBackups.needsFull(null, "w 100 50"))
    }

    @Test
    fun `nothing changes when the last backup is here or there is none`() {
        assertFalse(ModBackups.needsFull("w 100 50", "w 100 50"))
        assertFalse(ModBackups.needsFull(null, "w 0 0"))
    }
}
