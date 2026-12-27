// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.invite

import dev.permalan.cloud.dropbox.Tokens
import dev.permalan.config.CloudAccount
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SecretToStringTest {
    @Test
    fun `toString never contains tokens or app keys`() {
        val secret = "SECRET-VALUE-123"
        val texts = listOf(
            Invite("dropbox", secret + "k", secret + "r", "cloud", "World").toString(),
            CloudAccount("id", "dropbox", secret + "k", secret + "r", "Dropbox", 0L).toString(),
            Tokens(secret + "a", secret + "r", 3600L).toString(),
        )
        for (text in texts) assertFalse(secret in text, text)
    }
}
