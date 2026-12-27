// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

/** Cached access token for one refresh token; refreshes 60 s before expiry; thread-safe. */
class DriveTokenSource(
    refreshToken: String,
    private val broker: DriveBroker = DriveBroker(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()

    /** Follows [replaceRefreshToken], so open sessions pick up a token renewed after a revoke. */
    @Volatile
    private var refreshToken: String = refreshToken
    private var cachedToken: String? = null
    private var refreshAtMillis: Long = Long.MIN_VALUE

    /** Last broker failure kind seen by accessToken(), or null after a success. */
    @Volatile
    var lastFailure: DriveFailure? = null
        private set

    /**
     * Returns a valid access token, refreshing through the broker when the cached one is missing or
     * within 60 s of expiry, or when [forceRefresh] is set.
     *
     * @throws DriveAuthException when the broker cannot provide a token (failure kind in [lastFailure]).
     */
    fun accessToken(forceRefresh: Boolean = false): String {
        synchronized(lock) {
            val now = clock()
            val current = resolve(refreshToken)
            if (current != refreshToken) {
                refreshToken = current
                cachedToken = null
            }
            val cached = cachedToken
            if (!forceRefresh && cached != null && now < refreshAtMillis) return cached
            return try {
                val fresh = broker.refresh(refreshToken)
                cachedToken = fresh.accessToken
                refreshAtMillis = refreshAt(now, fresh.expiresInSeconds)
                lastFailure = null
                fresh.accessToken
            } catch (e: DriveAuthException) {
                lastFailure = e.failure
                throw e
            }
        }
    }

    private fun refreshAt(now: Long, expiresInSeconds: Long): Long {
        val seconds = expiresInSeconds.coerceAtLeast(0L)
        if (seconds > (Long.MAX_VALUE - now) / 1000L) return Long.MAX_VALUE
        return now + seconds * 1000L - REFRESH_MARGIN_MILLIS
    }

    /** Never prints the refresh token. */
    override fun toString(): String =
        "DriveTokenSource(refreshToken=${if (refreshToken.isEmpty()) "empty" else "***"})"

    companion object {
        private const val REFRESH_MARGIN_MILLIS = 60_000L
        private val replacements = java.util.concurrent.ConcurrentHashMap<String, String>()

        /**
         * Records that [old] was revoked and replaced by [new] (same Google account). Token sources still holding [old]
         * (an open world) switch to [new] on their next refresh; the revoke also invalidated their access token, so the
         * next Drive call gets 401 and refreshes at once.
         */
        @JvmStatic
        fun replaceRefreshToken(old: String, new: String) {
            if (old.isNotEmpty() && old != new) replacements[old] = new
        }

        private fun resolve(token: String): String {
            var t = token
            repeat(8) { t = replacements[t] ?: return t }
            return t
        }
    }
}
