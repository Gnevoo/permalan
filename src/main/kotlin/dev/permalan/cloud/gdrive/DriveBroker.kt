// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/** Why a broker call failed. */
enum class DriveFailure {
    /** The player's Google access is gone (invalid_grant, verifier_mismatch, expired handoff): sign in again. */
    SIGN_IN_AGAIN,
    /** PermaLAN's sign-in service cannot be reached or is failing (DNS, refused, timeout, 5xx, bad /health). */
    BROKER_DOWN,
    /** Too many requests: wait and retry. */
    RATE_LIMITED,
    /** Anything else (unexpected 4xx, bad JSON). */
    OTHER,
}

class DriveAuthException(val failure: DriveFailure, val code: String, cause: Throwable? = null) :
    IOException("Drive sign-in: $failure ($code)", cause)

data class DriveTokens(val accessToken: String, val refreshToken: String?, val expiresInSeconds: Long) {
    /** Never prints the tokens themselves. */
    override fun toString() = "DriveTokens(expiresIn=$expiresInSeconds)"
}

/**
 * Client for PermaLAN's Google Drive sign-in broker.
 *
 * The OAuth client secret lives in the broker, never in the mod: the mod opens the broker's sign-in
 * page with a PKCE challenge, receives a handoff id on its loopback port and claims the tokens with
 * the verifier. Later refreshes also go through the broker. The base URL can be overridden with the
 * `permalan.drive.broker` system property; `permalan.drive.client`, when set, is sent as the
 * optional `X-PermaLAN-Client` header.
 */
class DriveBroker(
    val baseUrl: String = defaultBaseUrl(),
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
    private val timeout: Duration = Duration.ofSeconds(20),
) {

    // For [googleAuthUrl]: must NOT follow redirects, because we need the Location header itself.
    private val redirectHttp: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }

    /** URL the player's browser opens to start the Google consent flow. */
    fun startUrl(port: Int, challenge: String): String = "$baseUrl/drive/start?port=$port&challenge=$challenge"

    /**
     * Resolves the broker's start URL into the Google accounts URL to open, by following the broker's
     * redirect one hop (302/303/307 with a `Location` header). Used for the Drive picker flow, where
     * the mod appends picker parameters to the Google URL instead of opening the broker page.
     */
    fun googleAuthUrl(port: Int, challenge: String): String {
        val request = requestBuilder(startUrl(port, challenge)).GET().build()
        val response = try {
            redirectHttp.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: IOException) {
            // ConnectException, HttpTimeoutException and other transport failures.
            throw DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable", e)
        } catch (e: IllegalArgumentException) {
            // UnresolvedAddressException is an IllegalArgumentException.
            throw DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw DriveAuthException(DriveFailure.OTHER, "interrupted", e)
        }
        val status = response.statusCode()
        val location = response.headers().firstValue("Location").map { it.trim() }.filter { it.isNotEmpty() }
        if (status == 302 || status == 303 || status == 307) {
            location.orElse(null)?.let { return it }
        }
        throw DriveAuthException(DriveFailure.BROKER_DOWN, "http_$status")
    }

    /** Claims the tokens for a finished sign-in handoff. The broker answer must include a refresh token. */
    fun claim(handoff: String, verifier: String): DriveTokens {
        val body = JsonObject().apply {
            addProperty("handoff", handoff)
            addProperty("verifier", verifier)
        }.toString()
        val json = postJson("/drive/claim", body)
        val accessToken = json.stringField("access_token")
            ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
        val refreshToken = json.stringField("refresh_token")
            ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
        return DriveTokens(accessToken, refreshToken, expiresInSeconds(json))
    }

    /** Exchanges the stored refresh token for a new access token; the result has no refresh token. */
    fun refresh(refreshToken: String): DriveTokens {
        val body = JsonObject().apply {
            addProperty("refresh_token", refreshToken)
        }.toString()
        val json = postJson("/drive/refresh", body)
        val accessToken = json.stringField("access_token")
            ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
        return DriveTokens(accessToken, null, expiresInSeconds(json))
    }

    /** True when `GET /health` answers 200 "ok" within the timeout. Never throws. */
    fun healthy(): Boolean = try {
        val request = requestBuilder("$baseUrl/health").GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        response.statusCode() == 200 && response.body().trim() == "ok"
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    } catch (e: Exception) {
        false
    }

    private fun postJson(path: String, body: String): JsonObject {
        val request = try {
            requestBuilder(baseUrl + path)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build()
        } catch (e: IllegalArgumentException) {
            throw DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable", e)
        }
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: IOException) {
            // ConnectException, HttpTimeoutException and other transport failures.
            throw DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable", e)
        } catch (e: IllegalArgumentException) {
            // UnresolvedAddressException is an IllegalArgumentException.
            throw DriveAuthException(DriveFailure.BROKER_DOWN, "unreachable", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw DriveAuthException(DriveFailure.OTHER, "interrupted", e)
        }
        return handleResponse(response)
    }

    private fun requestBuilder(url: String): HttpRequest.Builder {
        val builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
        clientId()?.let { builder.header("X-PermaLAN-Client", it) }
        return builder
    }

    private fun handleResponse(response: HttpResponse<String>): JsonObject {
        val status = response.statusCode()
        val json = parseJsonObject(response.body())
        if (status == 200) {
            return json ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
        }
        val code = json?.stringField("error")
        throw DriveAuthException(classify(status, code), code ?: "http_$status")
    }

    companion object {
        const val DEFAULT_URL = "https://permalan-drive-18f440813bab.herokuapp.com"

        private const val CLIENT_PROPERTY = "permalan.drive.client"
        private val SIGN_IN_AGAIN_CODES = setOf("invalid_grant", "verifier_mismatch", "expired")

        fun defaultBaseUrl(): String =
            System.getProperty("permalan.drive.broker")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: DEFAULT_URL

        /** Maps an HTTP status + broker error code to a failure kind (pure function, unit-tested). */
        fun classify(status: Int, code: String?): DriveFailure = when {
            status == 429 -> DriveFailure.RATE_LIMITED
            status >= 500 -> DriveFailure.BROKER_DOWN
            code != null && code in SIGN_IN_AGAIN_CODES -> DriveFailure.SIGN_IN_AGAIN
            // The service refuses this mod build: treat it like the service being unavailable.
            status == 403 && code == "unknown_client" -> DriveFailure.BROKER_DOWN
            else -> DriveFailure.OTHER
        }

        private fun clientId(): String? =
            System.getProperty(CLIENT_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }

        private fun parseJsonObject(body: String): JsonObject? = try {
            val element = JsonParser.parseString(body)
            if (element.isJsonObject) element.asJsonObject else null
        } catch (e: Exception) {
            null
        }

        private fun JsonObject.stringField(name: String): String? {
            val value = get(name) ?: return null
            if (!value.isJsonPrimitive) return null
            val primitive: JsonPrimitive = value.asJsonPrimitive
            if (!primitive.isString) return null
            return primitive.asString.takeIf { it.isNotEmpty() }
        }

        private fun expiresInSeconds(json: JsonObject): Long = try {
            (json.get("expires_in")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L).coerceAtLeast(0L)
        } catch (e: NumberFormatException) {
            throw DriveAuthException(DriveFailure.OTHER, "bad_response", e)
        }
    }
}
