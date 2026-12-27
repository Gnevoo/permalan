// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import java.nio.file.attribute.FileTime

/** When a file was written, as a sign of whether its contents are still the same. */
object FileTimes {
    /** The clock that files are marked with moves on in steps, of 16 ms at most. */
    private const val STEP_MILLIS = 50L

    /** On FAT, which rounds up as well. Some network drives have whole seconds. */
    private const val COARSE_STEP_MILLIS = 2_000L

    /**
     * How long it takes until a file with this [time] cannot be written again without getting another one. What is
     * read earlier may be replaced by something of the same size, and nobody would ever notice.
     */
    fun millisUntilSure(time: FileTime, now: Long = System.currentTimeMillis()): Long {
        val step = if (time.toInstant().nano == 0) COARSE_STEP_MILLIS else STEP_MILLIS
        val left = time.toMillis() + step - now
        // Farther in the future it is some other clock, and says nothing.
        return if (left in 1..2 * step) left else 0L
    }

    fun isSure(time: FileTime): Boolean = millisUntilSure(time) == 0L
}
