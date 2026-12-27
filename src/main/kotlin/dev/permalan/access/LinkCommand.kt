// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import dev.hopline.compat.playerOrNull
import dev.permalan.client.HostController
import dev.permalan.compat.tell
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.server.level.ServerPlayer

/**
 * `/permalan-link`: how a guest's PermaLAN talks to the host's. Nobody types it. A command, because every version and
 * loader carries it the same way and a host without this version just does not know it.
 */
object LinkCommand {
    const val NAME = "permalan-link"

    /** What the guest's game sends, without the slash. */
    fun proof(key: String, signature: String) = "$NAME proof $key $signature"
    const val REFRESH = "$NAME refresh"
    const val SYNC = "$NAME sync"
    const val ADDRESS = "$NAME address"

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            Commands.literal(NAME)
                .then(
                    Commands.literal("proof").then(
                        Commands.argument("answer", StringArgumentType.greedyString()).executes { ctx ->
                            val parts = StringArgumentType.getString(ctx, "answer").split(' ')
                            if (parts.size == 2) ctx.source.playerOrNull?.let { HostAccess.onProof(it, parts[0], parts[1]) }
                            1
                        },
                    ),
                )
                .then(
                    Commands.literal("refresh").executes { ctx ->
                        val backend = HostController.settingsContext().backend
                        val player = ctx.source.playerOrNull
                        if (backend != null && player != null) HostAccess.onReloadRequest(player, backend)
                        1
                    },
                )
                .then(
                    Commands.literal("sync").executes { ctx ->
                        ctx.source.playerOrNull?.withMenu { it.tell(dev.permalan.client.PermaLanClient.syncNow()) }
                        1
                    },
                )
                .then(
                    Commands.literal("address").executes { ctx ->
                        ctx.source.playerOrNull?.withMenu { player -> HostController.addressLines().forEach { player.tell(it) } }
                        1
                    },
                ),
        )
    }

    private fun ServerPlayer.withMenu(action: (ServerPlayer) -> Unit) {
        if (HostAccess.may(this, Permission.MENU)) action(this)
    }
}
