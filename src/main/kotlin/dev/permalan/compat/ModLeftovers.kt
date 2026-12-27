// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan

/**
 * What a mod received from the last host and would use as its own in the next world.
 *
 * Thaumaturge (All the Mods 11) keeps the aspects of all items in a static field. A guest gets them from the host,
 * and they are only cleared when a server stops. A guest who then opens a world sends them to themselves before the
 * mod has calculated the new ones, they point to registries that are gone, and the player is thrown out of the world.
 */
object ModLeftovers {

    private const val THAUMATURGE = "com.leclowndu93150.thaumaturge.content.aspect.AspectIndex"

    /** Between leaving a host and opening a world here. */
    fun clear() = emptyHolder("${THAUMATURGE}Holder", THAUMATURGE)

    /** Does `holder.set(value.EMPTY)` if the mod is there. */
    internal fun emptyHolder(holder: String, value: String) {
        try {
            val type = Class.forName(value)
            Class.forName(holder).getMethod("set", type).invoke(null, type.getField("EMPTY").get(null))
        } catch (_: ClassNotFoundException) {
            // Without the mod.
        } catch (e: ReflectiveOperationException) {
            PermaLan.LOG.warn("Could not clear {}: {}", holder, e.toString())
        }
    }
}
