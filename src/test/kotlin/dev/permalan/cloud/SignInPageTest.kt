// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths

class SignInPageTest {
    @Test
    fun successPageIsLocalizedSelfContainedAndHasKofi() {
        val es = SignInPage.success("Google Drive", spanish = true)
        val en = SignInPage.success("Google Drive", spanish = false)
        assertTrue(es.contains("lang=\"es\"") && es.contains("¡Google Drive conectado!"))
        assertTrue(en.contains("lang=\"en\"") && en.contains("Google Drive connected!"))
        assertTrue(es.contains(SignInPage.KOFI_URL))
        assertTrue(es.contains("data:image/png;base64,"), "logo is inlined")
        assertFalse(Regex("src=\"https?://").containsMatchIn(es), "no remote images or scripts (only the optional web font)")
        // Preview for manual review.
        val out = Paths.get("build", "signin-preview")
        Files.createDirectories(out)
        out.resolve("success-es.html").writeText(es)
        out.resolve("failure-en.html").writeText(SignInPage.failure("access_denied<x>", spanish = false))
    }

    @Test
    fun failureCodeIsEscaped() {
        val page = SignInPage.failure("<script>", spanish = true)
        assertTrue(page.contains("&lt;script&gt;"))
    }
}
