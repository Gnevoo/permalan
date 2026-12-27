// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import io.netty.buffer.Unpooled
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorldContentsTest {
    private fun same(a: String, b: String) =
        WorldContents.same(Unpooled.wrappedBuffer(a.toByteArray()), Unpooled.wrappedBuffer(b.toByteArray()))

    @Test
    fun `a recipe is the same whatever the order of the maps inside its items`() {
        assertTrue(same("fire:1,frost:2", "fire:1,frost:2"))
        assertTrue(same("fire:1,frost:2", "frost:2,fire:1"))
    }

    @Test
    fun `another amount or another item is another recipe`() {
        assertFalse(same("fire:1,frost:2", "fire:1,frost:3"))
        assertFalse(same("fire:1", "fire:1,frost:2"))
    }
}
