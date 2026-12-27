// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (RFC 7636, S256) helpers for the Google Drive sign-in through PermaLAN's broker.
 * The verifier never leaves the mod except in the broker claim call; the challenge travels in the
 * browser start URL.
 */
object DrivePkce {

    private val random = SecureRandom()

    /** 32 random bytes (SecureRandom), base64url without padding (43 chars). */
    fun newVerifier(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** base64url-no-padding of SHA-256(verifier ASCII bytes): 43 chars. */
    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }
}
