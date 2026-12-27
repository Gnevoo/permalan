// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PcIdTest {
    @field:TempDir
    lateinit var dir: Path

    @Test
    fun `the id is kept between launches`() {
        val file = dir.resolve("permalan").resolve("pc-id")
        assertEquals(PcId.load(file, "pc"), PcId.load(file, "pc"))
    }

    @Test
    fun `a game folder copied to another PC gets another id`() {
        val file = dir.resolve("pc-id")
        val original = PcId.load(file, "pc of Alex")
        val copy = Files.copy(file, dir.resolve("copied-pc-id"))
        assertNotEquals(original, PcId.load(copy, "pc of a friend"))
    }

    @Test
    fun `the id does not show the user or the path`() {
        // Only hex digits: a hash
        assertTrue(PcId.load(dir.resolve("pc-id"), PcId.machine(dir)).matches(Regex("[0-9a-f]{16}")))
    }
}
