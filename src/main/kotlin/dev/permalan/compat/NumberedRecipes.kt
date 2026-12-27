// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import kotlin.math.abs

/**
 * Mods that number their recipes as they make them: Sawmill has thousands, in another order and some more or less every
 * time a world's data is loaded, even on the same computer. Their names say nothing about what the recipes are.
 */
internal object NumberedRecipes {
    private const val FEWEST = 20

    /** Which mods, with how many recipes. */
    fun mods(ids: Collection<Any>): Map<String, Int> {
        val all = HashMap<String, Int>()
        val numbered = HashMap<String, Int>()
        for (id in ids) {
            val name = id.toString()
            val mod = modOf(name)
            all.merge(mod, 1, Int::plus)
            if (isNumbered(name)) numbered.merge(mod, 1, Int::plus)
        }
        return all.filter { (mod, count) -> count >= FEWEST && (numbered[mod] ?: 0) >= count * 0.9 }
    }

    /** The mods that have about as many of them [now] as [before]. */
    fun alike(before: Map<String, Int>, now: Map<String, Int>): Set<String> =
        before.filter { (mod, count) -> now[mod]?.let { abs(it - count) <= count / 10 } == true }.keys

    /** From `mod:path` and from what a key of a registry says of itself. */
    fun modOf(id: Any): String {
        val name = id.toString()
        val end = name.lastIndexOf(':')
        return if (end < 0) "" else name.substring(name.lastIndexOf(' ', end) + 1, end)
    }

    private fun isNumbered(name: String): Boolean {
        val end = if (name.endsWith("]")) name.length - 1 else name.length
        var i = end
        while (i > 0 && name[i - 1] in '0'..'9') i--
        return i < end && i > 0 && name[i - 1] == '_'
    }
}
