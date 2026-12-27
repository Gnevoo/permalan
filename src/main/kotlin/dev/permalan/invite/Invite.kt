// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.invite

import com.google.gson.Gson
import dev.hopline.util.Json
import java.util.Base64
import java.util.UUID

data class Invite(
    val provider: String,
    val appKey: String,
    val refreshToken: String,
    val cloudId: String,
    val name: String,
    /** The key of the world's creator, so that whoever joins knows whose permissions to believe. Null in old invites. */
    val creatorKey: String? = null,
) {
    /** Never prints the app key or refresh token: an invite grants access to the world's cloud. */
    override fun toString(): String =
        "Invite(provider=$provider, cloudId=$cloudId, name=$name, appKey=***, refreshToken=***)"
}

object InviteCodec {
    const val PREFIX = "permalan1:"
    private const val MAX_NAME_LENGTH = 64
    private const val MAX_KEY_LENGTH = 200
    private val VALID_PROVIDERS = setOf("dropbox", "gdrive", "gscript", "s3", "gboxes")
    private val gson: Gson = Json.compact

    private data class RawInvite(
        val provider: String? = null,
        val appKey: String? = null,
        val refreshToken: String? = null,
        val cloudId: String? = null,
        val name: String? = null,
        val creatorKey: String? = null,
    )

    fun encode(invite: Invite): String {
        val json = gson.toJson(invite)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
        return PREFIX + encoded
    }

    /**
     * Cuts a pasted invite out of a box that already held text ("localhostpermalan1:..."): returns
     * the invite part, or null when [text] has no invite or already starts with it.
     */
    fun trimToInvite(text: String): String? {
        // The last invite wins: one pasted after an old (masked, so unseen) invite replaces it.
        val start = text.lastIndexOf(PREFIX)
        if (start <= 0) return null
        return text.substring(start).trim()
    }

    fun decode(text: String): Invite? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(PREFIX)) return null
        val payload = trimmed.removePrefix(PREFIX)
        if (payload.isEmpty()) return null

        val bytes = try {
            Base64.getUrlDecoder().decode(payload)
        } catch (_: IllegalArgumentException) {
            return null
        }

        val raw = try {
            gson.fromJson(String(bytes, Charsets.UTF_8), RawInvite::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null

        val provider = raw.provider ?: return null
        if (provider !in VALID_PROVIDERS) return null

        val appKey = raw.appKey ?: return null
        if (appKey.isBlank()) return null

        val refreshToken = raw.refreshToken ?: return null
        if ((provider == "dropbox" || provider == "gdrive") && refreshToken.isBlank()) return null

        // A gboxes invite never carries a token (every member uses its own Google account) nor the
        // creator key: it points at the shared world through its member key "m:<indexId>".
        if (provider == "gboxes") {
            if (!appKey.startsWith("m:")) return null
        }

        val cloudId = raw.cloudId ?: return null
        if (!isValidUuid(cloudId)) return null

        val name = raw.name ?: return null
        return Invite(
            provider = provider,
            appKey = appKey,
            refreshToken = refreshToken,
            cloudId = cloudId,
            name = name.take(MAX_NAME_LENGTH),
            creatorKey = raw.creatorKey?.takeIf { it.length <= MAX_KEY_LENGTH },
        )
    }

    private fun isValidUuid(value: String): Boolean {
        return try {
            UUID.fromString(value).toString().equals(value, ignoreCase = true)
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}
