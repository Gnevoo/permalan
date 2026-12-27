// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.client.HostController
import dev.permalan.client.PermaLanClient
import dev.permalan.cloud.Backends
import dev.permalan.cloud.StorageBackend
import dev.permalan.compat.runServerCommand
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer

/**
 * What whoever plays on this computer may do in the world it is in, hosting it or not. The menu and the commands ask
 * here; they never look at who hosts.
 */
object LocalAccess {
    /** The permanent world being played and how to reach its cloud. [server] is null for a guest. */
    class World(val backend: StorageBackend, val cloudId: String, val server: IntegratedServer?)

    @JvmStatic
    fun mayUseMenu(): Boolean = may(Permission.MENU)

    fun may(permission: Permission): Boolean =
        if (PermaLanClient.isLocalHost()) HostAccess.hostMay(permission) else GuestAccess.current?.may(permission) == true

    /** The id of the permanent world being played, or null. */
    fun cloudId(): String? =
        if (PermaLanClient.isLocalHost()) HostController.settingsContext().cloudId else GuestAccess.current?.cloudId

    fun isCreator(): Boolean = cloudId()?.let { WorldAuthority.local.isCreator(it) } == true

    /** Whether what only the creator does is allowed: it is the creator, or it hosts a world whose creator is not known. */
    fun mayActAsCreator(): Boolean =
        isCreator() || (PermaLanClient.isLocalHost() && HostAccess.permissions() == null)

    /** Null outside permanent worlds, and for a guest who has no account for the world. Reads files. */
    fun world(): World? {
        if (PermaLanClient.isLocalHost()) {
            val context = HostController.settingsContext()
            return World(context.backend ?: return null, context.cloudId ?: return null, context.server)
        }
        val cloudId = GuestAccess.current?.cloudId ?: return null
        val account = PermaLanClient.store.accountForCloud(cloudId)?.let { PermaLanClient.store.account(it) } ?: return null
        return World(Backends.forWorld(account, cloudId), cloudId, null)
    }

    /** The world's settings or permissions changed in the cloud: whoever hosts has to use them now. */
    fun changed(world: World) {
        val mc = Minecraft.getInstance()
        val server = world.server
        if (server == null) {
            mc.execute { if (GuestAccess.current?.cloudId == world.cloudId) runServerCommand(mc, LinkCommand.REFRESH) }
        } else {
            server.execute { HostAccess.usePermissions(server, WorldAuthority.local.current(world.cloudId)) }
        }
    }
}
