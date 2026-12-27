// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.PermaLan
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.compat.ownUuid
import dev.permalan.compat.runServerCommand
import net.minecraft.client.Minecraft

/** Guest side: what the host says this player may do, and this PC's answers. */
object GuestAccess {
    /** The last word of the host of the world being played; null while hosting, in other worlds and with older hosts. */
    @Volatile
    var current: AccessPayload? = null
        private set

    /** Any thread. */
    @JvmStatic
    fun onAccess(access: AccessPayload) {
        val mc = Minecraft.getInstance()
        mc.execute {
            if (PermaLanClient.isLocalHost()) return@execute
            val entered = current?.challenge != access.challenge
            current = access
            if (entered) enter(mc, access)
        }
    }

    /** Called every tick: out of the world nothing the host said counts. */
    fun onClientTick(mc: Minecraft) {
        if (mc.level == null) current = null
    }

    private fun enter(mc: Minecraft, access: AccessPayload) {
        val uuid = ownUuid(mc) ?: return
        val name = mc.user.name
        val cloudId = access.cloudId
        Thread({
            val authority = WorldAuthority.local
            try {
                val answer = LinkCommand.proof(authority.ownKey, authority.prove(cloudId, access.challenge))
                mc.execute { runServerCommand(mc, answer) }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not prove who this player is: {}", e.toString())
            }
            try {
                val account = PermaLanClient.store.accountForCloud(cloudId)?.let { PermaLanClient.store.account(it) } ?: return@Thread
                val known = authority.enter(Backends.forWorld(account, cloudId), cloudId, uuid, name, Ownership.ownsWorld(cloudId))
                // The host opened the world before its creator was known.
                if (known != null && !access.creatorKnown) mc.execute { runServerCommand(mc, LinkCommand.REFRESH) }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not read the permissions of world {}: {}", cloudId, e.toString())
            }
        }, "PermaLAN-Access-Enter").apply { isDaemon = true }.start()
    }
}
