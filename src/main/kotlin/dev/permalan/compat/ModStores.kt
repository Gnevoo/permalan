// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import net.minecraft.server.MinecraftServer

/** Mods that write to files of their own at other times than Minecraft: a copy of the world needs what they still have in memory. */
object ModStores {
    /** Server thread. [all]: the copy is made right after this; otherwise the next one is near. */
    fun save(server: MinecraftServer, all: Boolean) {
        CobblemonStores.save(server, all)
        try {
            OpenPartiesStores.save(server, all)
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: Open Parties and Claims could not save: {}", (e.cause ?: e).toString())
        }
    }
}
