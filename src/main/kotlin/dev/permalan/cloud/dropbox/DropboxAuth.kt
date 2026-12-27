// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.dropbox

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import dev.permalan.util.longLenient
import dev.permalan.util.strLenient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

const val DROPBOX_DEFAULT_OAUTH_BASE = "https://api.dropboxapi.com"

private const val DROPBOX_AUTHORIZE_ENDPOINT = "https://www.dropbox.com/oauth2/authorize"

data class Pkce(val verifier: String, val challenge: String) {
    override fun toString(): String = "Pkce(verifier=***, challenge=$challenge)"
}

data class Tokens(val accessToken: String, val refreshToken: String?, val expiresInSeconds: Long) {
    /** Never prints the tokens themselves. */
    override fun toString(): String =
        "Tokens(accessToken=***, refreshToken=${if (refreshToken == null) "null" else "***"}, expiresInSeconds=$expiresInSeconds)"
}

private fun urlEncode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

/** Generates a PKCE verifier (64 URL-safe chars) and its S256 challenge (base64url, no padding). */
fun newPkce(): Pkce {
    val random = ByteArray(48)
    SecureRandom().nextBytes(random)
    val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(random)
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    return Pkce(verifier, challenge)
}

/** Builds the Dropbox OAuth 2 authorization URL for a public client using PKCE (S256) and offline access. */
fun authorizeUrl(appKey: String, pkce: Pkce, redirectUri: String, state: String): String {
    val params = listOf(
        "client_id" to appKey,
        "response_type" to "code",
        "code_challenge" to pkce.challenge,
        "code_challenge_method" to "S256",
        "token_access_type" to "offline",
        "redirect_uri" to redirectUri,
        "state" to state,
    )
    return DROPBOX_AUTHORIZE_ENDPOINT + "?" +
        params.joinToString("&") { (key, value) -> "$key=${urlEncode(value)}" }
}

/** Exchanges an authorization code (with PKCE verifier) for access/refresh tokens. */
fun exchangeCode(
    http: HttpClient,
    oauthBase: String = DROPBOX_DEFAULT_OAUTH_BASE,
    appKey: String,
    code: String,
    pkce: Pkce,
    redirectUri: String,
): Tokens = requestTokens(
    http,
    oauthBase,
    mapOf(
        "grant_type" to "authorization_code",
        "code" to code,
        "code_verifier" to pkce.verifier,
        "client_id" to appKey,
        "redirect_uri" to redirectUri,
    ),
)

/** Refreshes an access token using a refresh token. */
fun refresh(
    http: HttpClient,
    oauthBase: String = DROPBOX_DEFAULT_OAUTH_BASE,
    appKey: String,
    refreshToken: String,
): Tokens = requestTokens(
    http,
    oauthBase,
    mapOf(
        "grant_type" to "refresh_token",
        "refresh_token" to refreshToken,
        "client_id" to appKey,
    ),
)

private fun requestTokens(http: HttpClient, oauthBase: String, form: Map<String, String>): Tokens {
    val encodedForm = form.entries.joinToString("&") { (key, value) ->
        "${urlEncode(key)}=${urlEncode(value)}"
    }
    val request = HttpRequest.newBuilder(java.net.URI.create("${oauthBase.trimEnd('/')}/oauth2/token"))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(encodedForm, StandardCharsets.UTF_8))
        .build()
    val response = try {
        http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Dropbox token request interrupted", e)
    }
    if (response.statusCode() != 200) {
        // Deliberately do not include the response body: it may contain sensitive data.
        throw IOException("Dropbox token request failed: HTTP ${response.statusCode()}")
    }
    val json = try {
        JsonParser.parseString(response.body()).asJsonObject
    } catch (e: Exception) {
        throw IOException("Dropbox token response was not a JSON object", e)
    }
    val accessToken = json.strLenient("access_token")
        ?: throw IOException("Dropbox token response missing access_token")
    val refreshToken = json.strLenient("refresh_token")
    val expiresIn = json.longLenient("expires_in") ?: 0L
    return Tokens(accessToken, refreshToken, expiresIn)
}

/**
 * Minimal loopback HTTP receiver for the Dropbox OAuth redirect.
 * Listens on 127.0.0.1:[port] at `/callback`, captures the query parameters and answers the browser.
 */
class LoopbackReceiver(port: Int = 53682) : AutoCloseable {

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
    private val callback = CompletableFuture<Map<String, String>>()

    init {
        server.createContext("/callback") { exchange ->
            try {
                val params = parseQuery(exchange.requestURI.rawQuery)
                val html = if (params["error"].isNullOrEmpty() && params.containsKey("code")) SUCCESS_HTML else ERROR_HTML
                val bytes = html.toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
                exchange.responseHeaders.set("Cache-Control", "no-store")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { body -> body.write(bytes) }
                callback.complete(params)
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    /**
     * Waits for the OAuth callback and returns the `code` query parameter.
     * Throws on timeout, on a state mismatch, or when Dropbox reported an `error` parameter.
     */
    fun awaitCode(expectedState: String, timeoutMillis: Long): String {
        val params: Map<String, String> = try {
            callback.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw e
        } catch (e: ExecutionException) {
            throw IOException("OAuth callback failed", e.cause)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while waiting for OAuth callback", e)
        }
        val state = params["state"]
        if (state != expectedState) {
            throw IllegalStateException("OAuth state mismatch")
        }
        val error = params["error"]
        if (!error.isNullOrEmpty()) {
            throw IllegalStateException("OAuth error: $error")
        }
        return params["code"] ?: throw IllegalStateException("OAuth callback missing code")
    }

    override fun close() {
        server.stop(0)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val rawKey = if (idx >= 0) part.substring(0, idx) else part
            val rawValue = if (idx >= 0) part.substring(idx + 1) else ""
            result[URLDecoder.decode(rawKey, StandardCharsets.UTF_8)] =
                URLDecoder.decode(rawValue, StandardCharsets.UTF_8)
        }
        return result
    }

    private companion object {
        val SUCCESS_HTML = """
            <!DOCTYPE html>
            <html lang="es">
            <head><meta charset="utf-8"><title>PermaLAN</title></head>
            <body><p>PermaLAN: ya puedes cerrar esta pestaña y volver a Minecraft.</p></body>
            </html>
        """.trimIndent()

        val ERROR_HTML = """
            <!DOCTYPE html>
            <html lang="es">
            <head><meta charset="utf-8"><title>PermaLAN</title></head>
            <body><p>PermaLAN: no se pudo completar la autorizacion. Vuelve a Minecraft e intentalo de nuevo.</p></body>
            </html>
        """.trimIndent()
    }
}
