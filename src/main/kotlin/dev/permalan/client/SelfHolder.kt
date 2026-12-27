// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.permalan.lease.Holder
import dev.permalan.util.PcId
import net.minecraft.client.Minecraft

/** This player on this PC, as written in the lease. */
object SelfHolder {
    private val pc: String by lazy {
        val gameDir = Minecraft.getInstance().gameDirectory.toPath()
        PcId.load(gameDir.resolve("permalan").resolve("pc-id"), PcId.machine(gameDir))
    }

    fun of(mc: Minecraft, name: String = mc.user.name): Holder = Holder(mc.user.profileId.toString(), name, pc)
}
