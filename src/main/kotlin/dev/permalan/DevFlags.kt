// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

/**
 * Java system properties (`-Dname=value` in the launcher's JVM arguments) for testing and for
 * unusual networks. None is needed for normal play; each one is logged when it takes effect.
 *
 * - Transport restrictions are Hopline's (`hopline.transports`, `hopline.host.transports`), see
 *   [dev.hopline.DevFlags].
 * - `permalan.uploadIntervalSeconds=60`: periodic world upload every N seconds (min 30),
 *   instead of the world setting (5, 10 or 15 minutes).
 * - `permalan.compressLooseFiles=true`: store compressible loose world files deflate-compressed
 *   (manifest formatVersion 2). Off by default: readers support it, writers only with this flag.
 */
object DevFlags {
    const val UPLOAD_INTERVAL_SECONDS = "permalan.uploadIntervalSeconds"
    const val COMPRESS_LOOSE = "permalan.compressLooseFiles"

    /** The upload interval forced by [UPLOAD_INTERVAL_SECONDS], or null. */
    fun uploadIntervalMillis(): Long? =
        System.getProperty(UPLOAD_INTERVAL_SECONDS)?.trim()?.toLongOrNull()
            ?.coerceAtLeast(30L)
            ?.times(1000L)

    /** Loose-file compression is on by default; -Dpermalan.compressLooseFiles=false turns it off. */
    fun compressLooseFiles(): Boolean = System.getProperty(COMPRESS_LOOSE) != "false"
}
