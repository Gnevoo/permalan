// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

/** Sizes for the player, with one decimal. What there is never reads like as much as what is needed. */
internal object Gigabytes {
    private const val GB = 1L shl 30

    fun atMost(bytes: Long): String = text(bytes * 10 / GB)

    fun atLeast(bytes: Long): String = text((bytes * 10 + GB - 1) / GB)

    private fun text(tenths: Long) = "%.1f".format(tenths / 10.0)
}
