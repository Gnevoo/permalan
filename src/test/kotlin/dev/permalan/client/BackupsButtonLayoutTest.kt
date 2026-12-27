// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupsButtonLayoutTest {
    @Test
    fun `it never covers the search box or the title, at any window width`() {
        for (width in 320..960) for (title in listOf(60, 94, 120)) {
            val searchRight = width / 2 + 100
            val b = BackupsButtonLayout.place(width, title, searchRight, 22)
            assertTrue(b.x >= searchRight || b.y + b.height <= 22, "over the search box at $width: $b")
            assertTrue(b.x >= (width + title) / 2, "over the title at $width: $b")
            assertTrue(b.x + b.width <= width && b.width >= 80, "too small or outside at $width: $b")
        }
    }

    @Test
    fun `a wide window keeps the normal button`() {
        assertEquals(BackupsButtonLayout.Box(640 - 128, 6, 122, 20), BackupsButtonLayout.place(640, 94, 420, 22))
    }
}
