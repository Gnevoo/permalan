// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import com.google.gson.JsonParser
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Revokes a Google Drive refresh token at Google's OAuth 2.0 revoke endpoint.
 *
 * Every invite the world owner shared carries this token, so once Google revokes it those invites
 * stop working. The endpoint needs no client secret. The URL can be overridden with the
 * `permalan.drive.revokeUrl` system property (for tests). The token is never logged and never put
 * in an exception message.
 */
fun revokeGoogleToken(
    refreshToken: String,
    http: HttpClient = HttpClient.newBuilder().connectTimeout(REVOKE_TIMEOUT).build(),
): Boolean {
    val request = try {
        HttpRequest.newBuilder(URI.create(revokeUrl()))
            .timeout(REVOKE_TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "token=" + URLEncoder.encode(refreshToken, StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8,
                ),
            )
            .build()
    } catch (e: IllegalArgumentException) {
        throw IOException("Invalid Google token revoke URL", e)
    }
    val response = try {
        http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Google token revoke interrupted", e)
    } catch (e: IllegalArgumentException) {
        // UnresolvedAddressException (DNS failure) is an IllegalArgumentException, not an IOException.
        throw IOException("Could not reach Google to revoke the token", e)
    }
    val status = response.statusCode()
    if (status == 200) return true
    // Google answers 400 invalid_token when the token is already revoked or expired: that is the goal.
    if (status == 400 && errorCode(response.body()) == "invalid_token") return true
    return false
}

private const val DEFAULT_REVOKE_URL = "https://oauth2.googleapis.com/revoke"
private const val REVOKE_URL_PROPERTY = "permalan.drive.revokeUrl"
private val REVOKE_TIMEOUT: Duration = Duration.ofSeconds(15)

private fun revokeUrl(): String =
    System.getProperty(REVOKE_URL_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_REVOKE_URL

private fun errorCode(body: String): String? = try {
    val element = JsonParser.parseString(body)
    if (!element.isJsonObject) {
        null
    } else {
        val error = element.asJsonObject.get("error")
        if (error == null || !error.isJsonPrimitive || !error.asJsonPrimitive.isString) null
        else error.asString
    }
} catch (e: Exception) {
    null
}
