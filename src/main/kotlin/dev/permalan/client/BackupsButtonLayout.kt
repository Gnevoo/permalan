// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

/** Where the "PermaLAN backups" button goes on the world list: top right, never over the search box or the title. */
object BackupsButtonLayout {
    data class Box(val x: Int, val y: Int, val width: Int, val height: Int)

    private const val WIDTH = 122
    private const val HEIGHT = 20
    private const val MARGIN = 6
    private const val GAP = 4
    private const val MIN_HEIGHT = 12

    @JvmStatic
    fun place(screenWidth: Int, titleWidth: Int, searchRight: Int, searchTop: Int): Box {
        val besideSearch = screenWidth - MARGIN - WIDTH >= searchRight + GAP
        if (besideSearch || searchTop >= MARGIN + HEIGHT + 1) {
            return Box(screenWidth - MARGIN - WIDTH, MARGIN, WIDTH, HEIGHT)
        }
        // Narrow window: a lower button in the title row, as wide as the title leaves room for.
        val y = 3
        val height = (searchTop - y - 2).coerceIn(MIN_HEIGHT, HEIGHT)
        val left = maxOf(screenWidth - MARGIN - WIDTH, (screenWidth + titleWidth) / 2 + GAP)
        return Box(left, y, screenWidth - MARGIN - left, height)
    }
}
