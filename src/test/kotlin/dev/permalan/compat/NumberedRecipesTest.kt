// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import kotlin.test.Test
import kotlin.test.assertEquals

class NumberedRecipesTest {
    private val sawmill = (1..100).map { "sawmill:oak_stairs_$it" }

    @Test
    fun `a mod that numbers its recipes is recognised, one that numbers a few is not`() {
        val create = (1..50).map { "create:crushing/ore$it" } + (1..5).map { "create:mixing/brass_$it" }
        assertEquals(mapOf("sawmill" to 100), NumberedRecipes.mods(sawmill + create))
    }

    @Test
    fun `a handful of numbered recipes proves nothing`() {
        assertEquals(emptyMap(), NumberedRecipes.mods((1..5).map { "tiny:thing_$it" }))
    }

    @Test
    fun `the names of newer versions are understood too`() {
        assertEquals(mapOf("sawmill" to 100), NumberedRecipes.mods(sawmill.map { "ResourceKey[minecraft:recipe / $it]" }))
        assertEquals("sawmill", NumberedRecipes.modOf("sawmill:a/b_1"))
    }

    @Test
    fun `only about the same number of them is the same`() {
        val before = mapOf("sawmill" to 1000, "other" to 100, "gone" to 50)
        assertEquals(setOf("sawmill"), NumberedRecipes.alike(before, mapOf("sawmill" to 1095, "other" to 150)))
    }
}
