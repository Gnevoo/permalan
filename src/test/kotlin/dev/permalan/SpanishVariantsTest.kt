// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SpanishVariantsTest {
    /** 1.12.2 and older have .lang files, named es_ES instead of es_es before 1.11; the others JSON. */
    private fun texts(language: String): String? {
        val parts = language.split("_")
        val capitals = (parts.take(1) + parts.drop(1).map { it.uppercase() }).joinToString("_")
        return listOf("$language.json", "$language.lang", "$capitals.lang").firstNotNullOfOrNull {
            javaClass.getResource("/assets/permalan/lang/$it")?.readText()
        }
    }

    @Test
    fun `every variant of Spanish has the Spanish texts`() {
        val spanish = assertNotNull(texts("es_es"))
        for (variant in listOf("es_ar", "es_cl", "es_ec", "es_mx", "es_uy", "es_ve", "esan")) {
            assertEquals(spanish, texts(variant), variant)
        }
    }
}
