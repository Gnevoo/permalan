// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.handoff.Seamless
import net.minecraft.core.registries.BuiltInRegistries

/**
 * A guest uses the host's numbers for blocks, items and the like. When the player leaves, the mod loader goes back to
 * the game's own by emptying every registry and filling it again. The next host has its own server running by then, so
 * the numbers stay as they are until it leaves that world: a server tells its guests the ones it uses.
 */
object HostIds {
    private var trying = false
    private var heard = false

    /** Whether the registries can be kept from changing. Not if the mod loader does it in a way not known here. */
    val canStay: Boolean by lazy {
        //? if fabric {
        try {
            val type = Class.forName("net.fabricmc.fabric.impl.registry.sync.RemappableRegistry")
            val unmap = type.methods.first { it.name == "unmap" }
            trying = true
            unmap.invoke(BuiltInRegistries.REGISTRY.first { type.isInstance(it) }, *Array(unmap.parameterCount) { "PermaLAN" })
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Handoff: the numbers of blocks and items cannot be kept: {}", e.toString())
        } finally {
            trying = false
        }
        heard
        //?} else
        //true
    }

    /** The registries are about to change back. True to leave them as they are. */
    @JvmStatic
    fun stay(): Boolean {
        if (trying) heard = true
        return trying || Seamless.keepsServer
    }
}
