// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gdrive

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DrivePkceTest {

    private fun isUrlSafeBase64(text: String): Boolean =
        text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

    @Test
    fun newVerifierIs43UrlSafeCharsAndRandom() {
        val a = DrivePkce.newVerifier()
        val b = DrivePkce.newVerifier()
        assertEquals(43, a.length)
        assertTrue(isUrlSafeBase64(a), "verifier must be base64url without padding")
        assertEquals(43, b.length)
        assertNotEquals(a, b)
    }

    @Test
    fun challengeMatchesRfc7636AppendixBVector() {
        // RFC 7636 Appendix B. The verifier is the one the RFC encodes from its 32-octet example
        // (the challenge is the same one the spec quotes).
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            DrivePkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun challengeIs43UrlSafeCharsWithoutPadding() {
        val challenge = DrivePkce.challenge(DrivePkce.newVerifier())
        assertEquals(43, challenge.length)
        assertTrue(isUrlSafeBase64(challenge))
        assertFalse(challenge.contains('='))
    }
}
