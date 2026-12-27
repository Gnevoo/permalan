// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

/**
 * How long the next host waits when the host is gone: for the cloud, and for its own copy of the world. In a big
 * modpack the copy needs minutes to open and to load the world's data, as the older world in the cloud would, and what
 * has been played since then is only there. So the two are not measured with the same clock.
 */
internal class TakeOverWait(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val began = now()
    private var heardAt = began
    private var reservedAt: Long? = null

    val elapsed: Long get() = now() - began

    /** Only the silence of the cloud counts, not the time that passes while it answers. */
    fun cloudAnswered() {
        heardAt = now()
    }

    val isCloudSilent: Boolean get() = now() - heardAt > CLOUD_MILLIS

    val isTooLong: Boolean get() = elapsed > COPY_MILLIS

    /**
     * The copy will not be there soon: the world has to be kept for it, before somebody else goes on from the older one
     * in the cloud. Not at once, because until then a host that was only stuck can come back and nobody has lost
     * anything. After that the game itself has cut all its connections. True again when it has to be renewed.
     */
    val shouldReserve: Boolean get() = reservedAt?.let { now() - it > RENEW_MILLIS } ?: (elapsed > RESERVE_MILLIS)

    /** True the first time. */
    fun reserved(): Boolean = (reservedAt == null).also { reservedAt = now() }

    companion object {
        const val CLOUD_MILLIS = 60_000L
        const val COPY_MILLIS = 600_000L
        const val RESERVE_MILLIS = 30_000L
        const val RENEW_MILLIS = 20_000L
    }
}
