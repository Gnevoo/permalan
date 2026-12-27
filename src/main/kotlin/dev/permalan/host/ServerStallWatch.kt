// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

/**
 * Logs a warning when the Server thread stops ticking for a while, and says whether PermaLAN was
 * involved, so a log like Xtroz98's ("Can't keep up! 448 s") tells at once whose fault it was.
 * [check] is called about once a second from a PermaLAN thread; it never touches the server.
 */
class ServerStallWatch(
    private val tickCount: () -> Int,
    private val paused: () -> Boolean,
    /** Short description of what PermaLAN is doing on the Server thread right now, or null. */
    private val permalanOnServerThread: () -> String?,
    private val warn: (String) -> Unit,
    private val warnAfterMillis: Long = DEFAULT_WARN_AFTER_MILLIS,
    /** Top frames of the Server thread for the first warning ("where it is stuck"), or null. */
    private val serverThreadFrames: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastTick = Int.MIN_VALUE
    private var lastTickAt = 0L
    private var warned = false
    private var permalanSeen: String? = null

    @Synchronized
    fun check() {
        val now = clock()
        val tick = tickCount()
        if (tick != lastTick || paused()) {
            if (warned) {
                val s = (now - lastTickAt) / 1000
                warn("Server thread stalled for $s s; " + involvement(permalanSeen))
            }
            lastTick = tick
            lastTickAt = now
            warned = false
            permalanSeen = null
            return
        }
        val stalled = now - lastTickAt
        permalanOnServerThread()?.let { permalanSeen = it }
        if (!warned && stalled >= warnAfterMillis) {
            warned = true
            val where = serverThreadFrames()?.let { "; Server thread at $it" } ?: ""
            warn("Server thread has not ticked for ${stalled / 1000} s; " + involvement(permalanSeen) + where)
        }
    }

    private fun involvement(what: String?): String =
        if (what != null) {
            "PermaLAN was involved ($what)"
        } else {
            "PermaLAN was not involved (no PermaLAN task on the Server thread)"
        }

    companion object {
        const val DEFAULT_WARN_AFTER_MILLIS = 10_000L
    }
}
