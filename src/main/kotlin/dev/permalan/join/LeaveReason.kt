// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

/** Tells a guest the host sent away from one whose connection was lost: only the second goes back or takes over. */
object LeaveReason {
    private val SENT_AWAY = setOf(
        "multiplayer.disconnect.kicked",
        "multiplayer.disconnect.not_whitelisted",
        // Someone else came in with this account: going back would throw them out, and so on forever.
        "multiplayer.disconnect.duplicate_login",
    )

    /**
     * [key] is the translation key of the disconnect screen's reason. The game's own reasons for a lost
     * connection are always translated, so a plain text (null) was written by the host: the reason given
     * to /kick, or PermaLAN's own "you are not on the whitelist".
     */
    fun sentAway(key: String?): Boolean =
        key == null || key in SENT_AWAY ||
            key.startsWith("multiplayer.disconnect.banned") || key.startsWith("hopline.auth.")
}
