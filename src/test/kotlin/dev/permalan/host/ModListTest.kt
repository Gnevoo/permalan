// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModListTest {

    @Test
    fun `identical lists produce empty diff`() {
        val diff = ModList.diff(listOf("b@2.0", "a@1.0"), listOf("a@1.0", "b@2.0"))
        assertTrue(diff.isEmpty)
        assertFalse(diff.blocking)
        assertEquals(emptyList(), diff.missing)
        assertEquals(emptyList(), diff.extra)
        assertEquals(emptyList(), diff.changed)
    }

    @Test
    fun `missing mods are sorted and blocking`() {
        val diff = ModList.diff(
            cloud = listOf("z@1.0", "a@1.0", "m@2.0"),
            local = listOf("m@2.0"),
        )
        assertTrue(diff.blocking)
        assertFalse(diff.isEmpty)
        assertEquals(listOf("a", "z"), diff.missing)
        assertEquals(emptyList(), diff.extra)
        assertEquals(emptyList(), diff.changed)
    }

    @Test
    fun `extra mods are sorted and non-blocking`() {
        val diff = ModList.diff(
            cloud = listOf("a@1.0"),
            local = listOf("c@1.0", "a@1.0", "b@1.0"),
        )
        assertFalse(diff.blocking)
        assertFalse(diff.isEmpty)
        assertEquals(emptyList(), diff.missing)
        assertEquals(listOf("b", "c"), diff.extra)
        assertEquals(emptyList(), diff.changed)
    }

    @Test
    fun `version changes are detected and sorted by id`() {
        val diff = ModList.diff(
            cloud = listOf("z@1.0", "a@1.0", "b@2.0"),
            local = listOf("z@1.1", "a@1.0", "b@2.1"),
        )
        assertFalse(diff.blocking)
        assertFalse(diff.isEmpty)
        assertEquals(emptyList(), diff.missing)
        assertEquals(emptyList(), diff.extra)
        assertEquals(
            listOf(
                ModChange("b", "2.0", "2.1"),
                ModChange("z", "1.0", "1.1"),
            ),
            diff.changed,
        )
    }

    @Test
    fun `splits at first at-sign and treats missing at-sign as empty version`() {
        val diff = ModList.diff(
            cloud = listOf("a@1.0@beta", "no_ver"),
            local = listOf("a@1.0@rc1", "no_ver@1.0"),
        )
        assertFalse(diff.blocking)
        assertEquals(
            listOf(
                ModChange("a", "1.0@beta", "1.0@rc1"),
                ModChange("no_ver", "", "1.0"),
            ),
            diff.changed,
        )

        val same = ModList.diff(
            cloud = listOf("a@1.0@beta", "no_ver"),
            local = listOf("a@1.0@beta", "no_ver@"),
        )
        assertTrue(same.isEmpty)
    }

    @Test
    fun `json round trip sorts mods and includes version 1`() {
        val bytes = ModList.toJson(listOf("z@2", "a@1.0@beta", "m@3"))
        val json = String(bytes, Charsets.UTF_8)
        assertEquals("""{"version":1,"mods":["a@1.0@beta","m@3","z@2"]}""", json)
        assertEquals(listOf("a@1.0@beta", "m@3", "z@2"), ModList.fromJson(bytes))
    }

    @Test
    fun `json round trip includes sorted nested ids and fromJson ignores them`() {
        val bytes = ModList.toJson(listOf("z@2", "a@1.0"), setOf("cloth-config", "cardinal-components-base"))
        val json = String(bytes, Charsets.UTF_8)
        assertEquals(
            """{"version":1,"mods":["a@1.0","z@2"],"nested":["cardinal-components-base","cloth-config"]}""",
            json,
        )
        assertEquals(listOf("a@1.0", "z@2"), ModList.fromJson(bytes))
        assertEquals(setOf("cardinal-components-base", "cloth-config"), ModList.nestedFromJson(bytes))
    }

    @Test
    fun `toJson without nested omits field and nestedFromJson handles absent or malformed`() {
        val bytes = ModList.toJson(listOf("a@1.0"))
        assertEquals("""{"version":1,"mods":["a@1.0"]}""", String(bytes, Charsets.UTF_8))
        assertEquals(emptySet(), ModList.nestedFromJson(bytes))
        assertEquals(emptySet(), ModList.nestedFromJson("not json".toByteArray()))
    }

    @Test
    fun `client-only mods are recorded and read back (B56)`() {
        val bytes = ModList.toJson(listOf("create@6.0"), client = setOf("xaerominimap", "sodium"))
        assertEquals(listOf("create@6.0"), ModList.fromJson(bytes))
        assertEquals(setOf("sodium", "xaerominimap"), ModList.clientFromJson(bytes))
    }

    @Test
    fun `older records without the client field read as no client mods (B56)`() {
        val old = """{"version":1,"mods":["create@6.0"]}""".toByteArray()
        assertEquals(emptySet(), ModList.clientFromJson(old))
        assertEquals(emptySet(), ModList.clientFromJson("not json".toByteArray()))
        assertFalse(String(ModList.toJson(listOf("a@1")), Charsets.UTF_8).contains("client"))
    }

    @Test
    fun `ignored mods reach older versions through the client field and are told apart by new ones`() {
        val bytes = ModList.toJson(listOf("create@6", "waystones@1"), client = setOf("sodium"), ignored = setOf("waystones", "sodium"))
        val json = String(bytes, Charsets.UTF_8)
        assertTrue(json.contains(""""client":["sodium","waystones"]"""), json)
        // No longer ignored in the settings = compared again at once, whatever the last host wrote.
        assertEquals(setOf("sodium"), ModList.clientFromJson(bytes))
    }
}
