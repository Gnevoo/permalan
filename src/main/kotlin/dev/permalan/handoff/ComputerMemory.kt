// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path

/** Memory of the whole computer. */
object ComputerMemory {
    private const val EVERY_NANOS = 2_000_000_000L

    private var at = 0L
    private var last = Long.MAX_VALUE

    /** What other programs do not need, as of the last seconds. Without a way to know, more than anybody asks for. */
    val free: Long
        @Synchronized get() {
            val now = System.nanoTime()
            if (at == 0L || now - at > EVERY_NANOS) {
                last = try {
                    read(System.getProperty("os.name").lowercase())
                } catch (_: Throwable) {
                    Long.MAX_VALUE
                }
                at = System.nanoTime()
            }
            return last
        }

    private fun read(system: String): Long = when {
        system.startsWith("windows") ->
            (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).freeMemorySize
        system.startsWith("linux") -> available(Files.readAllLines(Path.of("/proc/meminfo")))
        else -> Long.MAX_VALUE // macOS calls nearly all of it used
    }

    /** The part that Linux uses for files, too, as it gives that up at once. */
    fun available(meminfo: List<String>): Long =
        meminfo.first { it.startsWith("MemAvailable:") }.filter(Char::isDigit).toLong() * 1024
}
