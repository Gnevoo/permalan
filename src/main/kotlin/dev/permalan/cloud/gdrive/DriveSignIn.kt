// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One-click sign-in: loopback receiver + browser + claim.
 *
 * The browser is sent to the broker's start URL; after Google consent the broker redirects it to
 * `http://127.0.0.1:<port>/permalan/drive?handoff=<id>` (or `?error=<code>`). The mod claims the
 * tokens with its PKCE verifier. The verifier and the handoff id are never logged.
 */
class DriveSignIn(
    private val broker: DriveBroker = DriveBroker(),
    private val openBrowser: (String) -> Unit,
    private val portRange: IntRange = 49152..65000,
    /** Language of the page the browser shows at the end (the game's language, from the caller). */
    private val spanish: Boolean = java.util.Locale.getDefault().language == "es",
) {

    /**
     * Blocks until the browser comes back (or [timeoutMs], or [isCancelled]); returns the tokens.
     *
     * With a non-empty [pickerFileIds], the browser is sent to the Google accounts URL (resolved
     * through the broker's redirect) with Drive picker parameters appended, so the flow opens the
     * file picker over the selected files; the rest of the flow is unchanged.
     */
    fun run(
        timeoutMs: Long = 300_000,
        pickerFileIds: List<String> = emptyList(),
        isCancelled: () -> Boolean = { false },
    ): DriveTokens {
        val verifier = DrivePkce.newVerifier()
        val challenge = DrivePkce.challenge(verifier)
        val callback = CompletableFuture<Callback>()
        val server = bindLoopback(callback)
        try {
            server.start()
            val startUrl = if (pickerFileIds.isEmpty()) {
                broker.startUrl(server.address.port, challenge)
            } else {
                pickerUrl(server.address.port, challenge, pickerFileIds)
            }
            try {
                openBrowser(startUrl)
            } catch (e: Exception) {
                throw DriveAuthException(DriveFailure.OTHER, "browser_failed", e)
            }
            val outcome = awaitCallback(callback, timeoutMs, isCancelled)
            return complete(outcome, verifier)
        } finally {
            runCatching { server.stop(0) }
        }
    }

    /** Google accounts URL with picker parameters; the challenge stays in the loopback handshake. */
    private fun pickerUrl(port: Int, challenge: String, fileIds: List<String>): String {
        val googleUrl = broker.googleAuthUrl(port, challenge)
        val separator = if ('?' in googleUrl) '&' else '?'
        val ids = URLEncoder.encode(fileIds.joinToString(","), StandardCharsets.UTF_8)
        return "$googleUrl${separator}trigger_onepick=true&allow_multiple=true&file_ids=$ids"
    }

    private fun complete(outcome: Callback, verifier: String): DriveTokens {
        val error = outcome.error
        if (error != null) throw failureFor(error)
        val handoff = outcome.handoff ?: throw DriveAuthException(DriveFailure.OTHER, "bad_request")
        return broker.claim(handoff, verifier)
    }

    private fun awaitCallback(
        callback: CompletableFuture<Callback>,
        timeoutMs: Long,
        isCancelled: () -> Boolean,
    ): Callback {
        val deadlineNanos = System.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
        while (true) {
            if (isCancelled()) throw DriveAuthException(DriveFailure.OTHER, "cancelled")
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0L) {
                callback.getNow(null)?.let { return it }
                throw DriveAuthException(DriveFailure.OTHER, "timeout")
            }
            val waitMs = minOf(POLL_MILLIS, remainingMs).coerceAtLeast(1L)
            try {
                return callback.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                // Poll again: check cancellation and the deadline.
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DriveAuthException(DriveFailure.OTHER, "cancelled", e)
            } catch (e: ExecutionException) {
                throw DriveAuthException(DriveFailure.OTHER, "callback_failed", e.cause)
            }
        }
    }

    private fun bindLoopback(callback: CompletableFuture<Callback>): HttpServer {
        if (portRange.isEmpty()) throw DriveAuthException(DriveFailure.OTHER, "no_port")
        val random = ThreadLocalRandom.current()
        var lastError: IOException? = null
        repeat(BIND_ATTEMPTS) {
            val port = if (portRange.first == portRange.last) {
                portRange.first
            } else {
                random.nextInt(portRange.first, portRange.last + 1)
            }
            val server = try {
                HttpServer.create(InetSocketAddress(LOOPBACK_V4, port), 0)
            } catch (e: IOException) {
                // Port in use, or reserved by the OS (Windows WinError 10013): try another one.
                lastError = e
                return@repeat
            }
            server.createContext("/") { exchange -> handleCallback(exchange, callback) }
            return server
        }
        throw DriveAuthException(DriveFailure.OTHER, "no_port", lastError)
    }

    private fun handleCallback(exchange: HttpExchange, callback: CompletableFuture<Callback>) {
        try {
            if (exchange.requestURI.path != CALLBACK_PATH) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            val outcome = parseOutcome(exchange.requestURI.rawQuery)
            try {
                val code = outcome.error
                val html = if (code == null) dev.permalan.cloud.SignInPage.success("Google Drive", spanish)
                else dev.permalan.cloud.SignInPage.failure(code, spanish)
                val bytes = html.toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
                exchange.responseHeaders.set("Cache-Control", "no-store")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { body -> body.write(bytes) }
            } catch (e: IOException) {
                // The browser tab went away; the outcome still reaches run().
            }
            callback.complete(outcome)
        } catch (e: Exception) {
            runCatching { exchange.sendResponseHeaders(500, -1) }
        } finally {
            exchange.close()
        }
    }

    private fun parseOutcome(rawQuery: String?): Callback {
        val params = parseQuery(rawQuery)
        val error = params["error"]?.takeIf { it.isNotEmpty() }
        if (error != null) return Callback(handoff = null, error = error)
        val handoff = params["handoff"]?.takeIf { it.isNotEmpty() }
        if (handoff != null) return Callback(handoff = handoff, error = null)
        return Callback(handoff = null, error = "bad_request")
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val rawKey = if (idx >= 0) part.substring(0, idx) else part
            val rawValue = if (idx >= 0) part.substring(idx + 1) else ""
            val key = runCatching { URLDecoder.decode(rawKey, StandardCharsets.UTF_8) }.getOrDefault(rawKey)
            val value = runCatching { URLDecoder.decode(rawValue, StandardCharsets.UTF_8) }.getOrDefault(rawValue)
            result[key] = value
        }
        return result
    }

    private fun failureFor(code: String): DriveAuthException = when (code) {
        "access_denied" -> DriveAuthException(DriveFailure.SIGN_IN_AGAIN, code)
        "scope_not_granted" -> DriveAuthException(DriveFailure.SIGN_IN_AGAIN, code)
        "google_unreachable" -> DriveAuthException(DriveFailure.BROKER_DOWN, code)
        else -> DriveAuthException(DriveFailure.OTHER, code)
    }

    private data class Callback(val handoff: String?, val error: String?) {
        /** Never prints the handoff id. */
        override fun toString(): String =
            "Callback(handoff=${if (handoff == null) "null" else "***"}, error=$error)"
    }

    private companion object {
        const val CALLBACK_PATH = "/permalan/drive"
        const val POLL_MILLIS = 200L
        const val BIND_ATTEMPTS = 25

        // Explicit IPv4: NeoForge sets preferIPv6Addresses=system, so getLoopbackAddress() can be ::1
        // while the broker redirects to 127.0.0.1.
        val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        fun escapeHtml(text: String): String = buildString(text.length) {
            for (ch in text) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }
}
