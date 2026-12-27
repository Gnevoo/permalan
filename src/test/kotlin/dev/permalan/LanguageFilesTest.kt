// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

class LanguageFilesTest {
    private val folder = generateSequence(File(".").absoluteFile.normalize()) { it.parentFile }
        .first { File(it, "hopline-api.txt").isFile }.resolve("src/main/resources/assets/permalan/lang")

    @Suppress("DEPRECATION") // parseString is not in the Gson of the oldest versions
    private fun texts(language: String): Map<String, String> =
        JsonParser().parse(File(folder, "$language.json").readText(Charsets.UTF_8)).asJsonObject
            .entrySet().associate { (key, value) -> key to value.asString }

    /** The game shows a text with any other placeholder as it is written, for example "%d days". */
    @Test
    fun `texts only use the placeholders the game knows`() {
        for (language in listOf("en_us", "es_es")) {
            val wrong = texts(language).filterValues { text ->
                PLACEHOLDER.findAll(text).any { it.value != "%%" && !GOOD.matches(it.value) }
            }
            assertEquals(emptyMap(), wrong, language)
        }
    }

    @Test
    fun `both languages have the same texts`() {
        assertEquals(texts("en_us").keys, texts("es_es").keys)
    }

    private companion object {
        /** What the game takes for a placeholder; any other "%" is just a sign. */
        val PLACEHOLDER = Regex("%(?:\\d+\\$)?(?:[A-Za-z%]|$)")
        val GOOD = Regex("%(?:\\d+\\$)?s")
    }
}
