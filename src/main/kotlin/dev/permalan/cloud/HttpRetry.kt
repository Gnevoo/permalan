// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import dev.permalan.PermaLan
import java.io.IOException
import java.net.http.HttpResponse

/**
 * The retry loop shared by the Dropbox and S3 backends.
 *
 * - Transport I/O errors (no response received) are retried with exponential backoff. This is safe
 *   even for conditional (CAS) writes: the request never completed, so nothing was committed.
 * - 429 and 503 are retried, honouring `Retry-After` (capped at [MAX_BACKOFF_MILLIS]).
 * - 500, 502 and 504 are retried only when [retryOnServerError] is true; conditional writes pass
 *   false, because the write may have been committed before the error.
 * - [onResponse] sees every response first; returning true means it handled the response (for
 *   example a 401 that refreshed the token) and the request is sent again at once, without counting
 *   as an attempt.
 *
 * Throttling and transport/server errors each give up after [MAX_ATTEMPTS] tries.
 */
internal object HttpRetry {
    const val MAX_ATTEMPTS = 5
    const val DEFAULT_BACKOFF_MILLIS = 2_000L
    const val MAX_BACKOFF_MILLIS = 30_000L

    fun <T> send(
        what: String,
        sleeper: (Long) -> Unit,
        retryOnServerError: Boolean,
        closeBody: (T) -> Unit,
        onResponse: (HttpResponse<T>) -> Boolean = { false },
        attempt: () -> HttpResponse<T>,
    ): HttpResponse<T> {
        var throttleAttempts = 0
        var transportRetries = 0
        var backoffMillis = DEFAULT_BACKOFF_MILLIS
        while (true) {
            val response = try {
                attempt()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("$what interrupted", e)
            } catch (e: IOException) {
                transportRetries++
                if (transportRetries >= MAX_ATTEMPTS) {
                    PermaLan.LOG.warn("{}: I/O error after {} attempts", what, MAX_ATTEMPTS)
                    throw IOException("$what failed with an I/O error after $MAX_ATTEMPTS attempts", e)
                }
                PermaLan.LOG.warn("{}: I/O error (retrying {}/{})", what, transportRetries + 1, MAX_ATTEMPTS)
                sleeper(backoffMillis)
                backoffMillis = minOf(backoffMillis * 2, MAX_BACKOFF_MILLIS)
                continue
            }
            if (onResponse(response)) continue
            val status = response.statusCode()
            val throttled = status == 429 || status == 503
            val serverError = retryOnServerError && (status == 500 || status == 502 || status == 504)
            if (!throttled && !serverError) return response

            closeBody(response.body())
            val tries = if (throttled) ++throttleAttempts else ++transportRetries
            if (tries >= MAX_ATTEMPTS) {
                PermaLan.LOG.warn("{}: HTTP {} after {} attempts", what, status, MAX_ATTEMPTS)
                throw IOException("$what failed with HTTP $status after $MAX_ATTEMPTS attempts")
            }
            PermaLan.LOG.warn("{}: HTTP {} (retrying {}/{})", what, status, tries + 1, MAX_ATTEMPTS)
            sleeper(if (throttled) retryAfterMillis(response) ?: backoffMillis else backoffMillis)
            backoffMillis = minOf(backoffMillis * 2, MAX_BACKOFF_MILLIS)
        }
    }

    /** `Retry-After` in whole seconds, capped at [MAX_BACKOFF_MILLIS]; null when absent or not a number. */
    fun retryAfterMillis(response: HttpResponse<*>): Long? {
        val header = response.headers().firstValue("Retry-After").orElse(null) ?: return null
        val seconds = header.trim().toLongOrNull() ?: return null
        if (seconds < 0) return 0L
        // Compare in seconds first: a huge value would overflow when turned into milliseconds.
        return if (seconds >= MAX_BACKOFF_MILLIS / 1000) MAX_BACKOFF_MILLIS else seconds * 1000L
    }
}
