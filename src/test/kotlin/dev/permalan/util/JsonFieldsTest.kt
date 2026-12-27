// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.hopline.util.arr
import dev.hopline.util.obj
import dev.hopline.util.str
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonFieldsTest {

    private val json: JsonObject = JsonParser.parseString(
        """
        {
          "s": "text", "n": 42, "frac": 1.9, "numStr": "123", "t": true, "f": false, "tStr": "true",
          "nul": null, "o": {"k": "v"}, "a": [1, 2], "one": ["x"], "oneNum": [7]
        }
        """,
    ).asJsonObject

    @Test
    fun strReadsAnyPrimitiveAndRejectsTheRest() {
        assertEquals("text", json.str("s"))
        assertEquals("42", json.str("n"))
        assertEquals("true", json.str("t"))
        assertNull(json.str("missing"))
        assertNull(json.str("nul"))
        assertNull(json.str("o"))
        assertNull(json.str("a"))
        assertNull(json.str("one"))
    }

    @Test
    fun longCoercesPrimitivesAndThrowsOnNonNumericText() {
        assertEquals(42L, json.long("n"))
        assertEquals(1L, json.long("frac"))
        assertEquals(123L, json.long("numStr"))
        assertNull(json.long("missing"))
        assertNull(json.long("nul"))
        assertNull(json.long("o"))
        assertNull(json.long("oneNum"))
        assertFailsWith<NumberFormatException> { json.long("s") }
        assertFailsWith<NumberFormatException> { json.long("t") }
    }

    @Test
    fun boolParsesPrimitivesWithoutThrowing() {
        assertEquals(true, json.bool("t"))
        assertEquals(false, json.bool("f"))
        assertEquals(true, json.bool("tStr"))
        assertEquals(false, json.bool("s"))
        assertEquals(false, json.bool("n"))
        assertNull(json.bool("missing"))
        assertNull(json.bool("nul"))
        assertNull(json.bool("o"))
        assertNull(json.bool("a"))
    }

    @Test
    fun objAndArrOnlyMatchTheirOwnType() {
        assertEquals("v", json.obj("o")?.str("k"))
        assertNull(json.obj("missing"))
        assertNull(json.obj("nul"))
        assertNull(json.obj("a"))
        assertNull(json.obj("s"))
        assertEquals(2, json.arr("a")?.size())
        assertNull(json.arr("missing"))
        assertNull(json.arr("nul"))
        assertNull(json.arr("o"))
        assertNull(json.arr("s"))
    }

    @Test
    fun strLenientSkipsOnlyNullAndCoercesTheRest() {
        assertEquals("text", json.strLenient("s"))
        assertEquals("42", json.strLenient("n"))
        assertNull(json.strLenient("missing"))
        assertNull(json.strLenient("nul"))
        assertEquals("x", json.strLenient("one"))
        assertFailsWith<UnsupportedOperationException> { json.strLenient("o") }
        assertFailsWith<IllegalStateException> { json.strLenient("a") }
    }

    @Test
    fun longLenientSkipsOnlyNullAndCoercesTheRest() {
        assertEquals(42L, json.longLenient("n"))
        assertEquals(123L, json.longLenient("numStr"))
        assertEquals(7L, json.longLenient("oneNum"))
        assertNull(json.longLenient("missing"))
        assertNull(json.longLenient("nul"))
        assertFailsWith<NumberFormatException> { json.longLenient("s") }
        assertFailsWith<UnsupportedOperationException> { json.longLenient("o") }
    }

    @Test
    fun boolLenientSkipsOnlyNullAndCoercesTheRest() {
        assertTrue(json.boolLenient("t")!!)
        assertFalse(json.boolLenient("f")!!)
        assertEquals(false, json.boolLenient("s"))
        assertNull(json.boolLenient("missing"))
        assertNull(json.boolLenient("nul"))
        assertFailsWith<UnsupportedOperationException> { json.boolLenient("o") }
    }
}
