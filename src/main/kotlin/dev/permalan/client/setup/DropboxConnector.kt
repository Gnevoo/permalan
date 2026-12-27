// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.permalan.PermaLan
import dev.permalan.cloud.Quota
import dev.permalan.cloud.dropbox.DropboxBackend
import dev.permalan.cloud.dropbox.LoopbackReceiver
import dev.permalan.cloud.dropbox.authorizeUrl
import dev.permalan.cloud.dropbox.exchangeCode
import dev.permalan.cloud.dropbox.newPkce
import java.net.BindException
import java.net.http.HttpClient
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

const val DROPBOX_REDIRECT_URI = "http://127.0.0.1:53682/callback"
const val DROPBOX_CREATE_APP_URL = "https://www.dropbox.com/developers/apps/create"

sealed interface ConnectResult {
    data class Ok(val refreshToken: String, val quota: Quota) : ConnectResult
    data class Failed(val reasonKey: String, val detail: String? = null) : ConnectResult
}

class DropboxConnector(
    private val openBrowser: (String) -> Unit,
    private val http: HttpClient = HttpClient.newHttpClient(),
    private val port: Int = 53682,
    private val timeoutMillis: Long = 5 * 60_000,
) {
    private val cancelled = AtomicBoolean(false)

    companion object {
        private val APP_KEY_REGEX = Regex("^[a-z0-9]{10,20}$")

        fun isPlausibleAppKey(key: String): Boolean = APP_KEY_REGEX.matches(key.trim())
    }

    fun connect(appKey: String): CompletableFuture<ConnectResult> {
        cancelled.set(false)
        val future = CompletableFuture<ConnectResult>()
        val trimmedKey = appKey.trim()

        val thread = Thread({
            runConnect(trimmedKey, future)
        }, "PermaLAN-DropboxConnect")
        thread.isDaemon = true
        thread.start()
        return future
    }

    fun cancel() {
        cancelled.set(true)
    }

    private fun runConnect(appKey: String, future: CompletableFuture<ConnectResult>) {
        try {
            if (!isPlausibleAppKey(appKey)) {
                future.complete(ConnectResult.Failed("permalan.setup.error.bad_key"))
                return
            }

            val redirectUri = if (port == 53682) DROPBOX_REDIRECT_URI else "http://127.0.0.1:$port/callback"

            val receiver = try {
                LoopbackReceiver(port)
            } catch (e: BindException) {
                PermaLan.LOG.warn("Dropbox loopback port {} is busy: {}", port, e.message)
                future.complete(ConnectResult.Failed("permalan.setup.error.port_busy", port.toString()))
                return
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to start Dropbox loopback receiver on port {}: {}", port, e.message)
                future.complete(ConnectResult.Failed("permalan.setup.error.generic", e.message))
                return
            }

            receiver.use { rx ->
                val pkce = newPkce()
                val state = UUID.randomUUID().toString()
                val url = authorizeUrl(appKey, pkce, redirectUri, state)

                PermaLan.LOG.info("Opening Dropbox authorization URL in browser (port {})", port)
                openBrowser(url)

                val deadline = System.currentTimeMillis() + timeoutMillis
                var code: String? = null
                while (true) {
                    if (cancelled.get()) {
                        PermaLan.LOG.info("Dropbox connection cancelled by user")
                        future.complete(ConnectResult.Failed("permalan.setup.error.cancelled"))
                        return
                    }
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        PermaLan.LOG.warn("Dropbox authorization timed out")
                        future.complete(ConnectResult.Failed("permalan.setup.error.timeout"))
                        return
                    }
                    try {
                        code = rx.awaitCode(state, minOf(1000L, remaining))
                        break
                    } catch (_: TimeoutException) {
                        // Poll again to check cancellation or total timeout.
                    } catch (e: IllegalStateException) {
                        val msg = e.message ?: ""
                        if (msg.contains("access_denied")) {
                            PermaLan.LOG.info("Dropbox authorization denied by user")
                            future.complete(ConnectResult.Failed("permalan.setup.error.denied"))
                        } else {
                            PermaLan.LOG.warn("Dropbox OAuth callback error: {}", msg)
                            future.complete(ConnectResult.Failed("permalan.setup.error.generic", e.message))
                        }
                        return
                    }
                }

                if (cancelled.get()) {
                    PermaLan.LOG.info("Dropbox connection cancelled by user")
                    future.complete(ConnectResult.Failed("permalan.setup.error.cancelled"))
                    return
                }

                PermaLan.LOG.info("Exchanging Dropbox authorization code")
                val tokens = exchangeCode(
                    http = http,
                    appKey = appKey,
                    code = code,
                    pkce = pkce,
                    redirectUri = redirectUri,
                )
                val refreshToken = tokens.refreshToken
                if (refreshToken.isNullOrBlank()) {
                    PermaLan.LOG.warn("Dropbox OAuth response did not include a refresh token")
                    future.complete(ConnectResult.Failed("permalan.setup.error.no_refresh"))
                    return
                }

                PermaLan.LOG.info("Verifying Dropbox quota")
                val quota = DropboxBackend(appKey, refreshToken, http = http).quota()
                PermaLan.LOG.info("Dropbox account connected ({} bytes free)", quota.freeBytes)
                future.complete(ConnectResult.Ok(refreshToken, quota))
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Dropbox connection failed: {}", e.message)
            future.complete(ConnectResult.Failed("permalan.setup.error.generic", e.message))
        } catch (t: Throwable) {
            PermaLan.LOG.error("Unexpected error during Dropbox connection", t)
            future.complete(ConnectResult.Failed("permalan.setup.error.generic", t.message))
        }
    }
}
