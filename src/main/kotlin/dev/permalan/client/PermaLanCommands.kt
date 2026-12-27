// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.exceptions.CommandSyntaxException
import dev.permalan.PermaLan
import dev.permalan.access.GuestAccess
import dev.permalan.access.LinkCommand
import dev.permalan.access.LocalAccess
import dev.permalan.access.Permission
import dev.permalan.access.PermissionEditor
import dev.permalan.access.WorldAuthority
import dev.permalan.access.WorldPermissions
import dev.permalan.compat.clientRequirement
import dev.permalan.compat.clientSuggestions
import dev.permalan.compat.onlineProfiles
import dev.permalan.compat.runServerCommand
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/**
 * `/permalan`: runs on the player's own computer, hosting or not. Each part shows up only for whoever may use it, and
 * answers in the chat. One tree for every loader; those without client commands of their own use [run] and [suggest].
 */
object PermaLanCommands {
    private const val NAME = "permalan"
    private const val ALL = "all"

    /** For the loaders that have no command source on the client. */
    private val own by lazy { CommandDispatcher<Unit>().also { it.register(tree()) } }

    @JvmStatic
    fun <S> tree(): LiteralArgumentBuilder<S> =
        node<S>(NAME).requires(clientRequirement { PermaLanClient.isLocalHost() || GuestAccess.current != null })
            .then(command<S>("enable", { PermaLanClient.isLocalHost() }) { say(PermaLanClient.enable()) })
            .then(command<S>("menu", LocalAccess::mayUseMenu) { PermaLanClient.openMenu() })
            .then(command<S>("status", LocalAccess::mayUseMenu) { PermaLanClient.openMenu() })
            .then(command<S>("address", LocalAccess::mayUseMenu) { hostOr(LinkCommand.ADDRESS) { PermaLanClient.address() } })
            .then(command<S>("invite", LocalAccess::mayUseMenu) { PermaLanClient.invite() })
            .then(command<S>("sync", LocalAccess::mayUseMenu) { hostOr(LinkCommand.SYNC) { say(PermaLanClient.syncNow()) } })
            .then(
                node<S>("perms").requires(clientRequirement { LocalAccess.cloudId() != null })
                    .then(command<S>("list", LocalAccess::mayUseMenu, ::list))
                    .then(change<S>("grant") { before, chosen -> before + chosen })
                    .then(change<S>("revoke") { before, chosen -> before - chosen })
                    .then(command<S>("claim", PermissionEditor::mayClaim, ::claim))
                    .then(command<S>("retrust", { !LocalAccess.isCreator() }, ::trustAgain)),
            )

    /** Runs what the player wrote if it is this command (with its slash). Says whether it was. */
    @JvmStatic
    fun run(line: String): Boolean {
        val command = line.trim().removePrefix("/")
        if (!line.trim().startsWith("/") || command.substringBefore(' ') != NAME) return false
        try {
            own.execute(command, Unit)
        } catch (e: CommandSyntaxException) {
            val usage = own.getSmartUsage(own.root, Unit).values.joinToString("  ") { "/$it" }
            say(if (usage.isEmpty()) Component.translatable("permalan.perms.not_allowed") else Component.literal(usage))
        }
        return true
    }

    /** What can follow [line], which starts without a slash. */
    @JvmStatic
    fun suggest(line: String): List<String> =
        own.getCompletionSuggestions(own.parse(line, Unit)).getNow(null)?.list.orEmpty().map { it.text }

    private fun <S> node(name: String): LiteralArgumentBuilder<S> = LiteralArgumentBuilder.literal(name)

    private fun <S> command(name: String, allowed: () -> Boolean, action: () -> Unit): LiteralArgumentBuilder<S> =
        node<S>(name).requires(clientRequirement(allowed)).executes {
            action()
            1
        }

    /** `grant` and `revoke`: a player and one permission, or all. */
    private fun <S> change(
        name: String,
        result: (Set<Permission>, Set<Permission>) -> Set<Permission>,
    ): LiteralArgumentBuilder<S> {
        val player = RequiredArgumentBuilder.argument<S, String>("player", com.mojang.brigadier.arguments.StringArgumentType.word())
            .suggests(clientSuggestions(::knownNames))
        for (id in Permission.values().map { it.id } + ALL) {
            player.then(
                node<S>(id).executes { ctx ->
                    val chosen = if (id == ALL) Permission.values().toSet() else setOfNotNull(Permission.byId(id))
                    change(playerName(ctx)) { result(it, chosen) }
                    1
                },
            )
        }
        return node<S>(name).requires(clientRequirement(LocalAccess::isCreator)).then(player)
    }

    private fun <S> playerName(ctx: CommandContext<S>): String = ctx.getArgument("player", String::class.java)

    private fun change(name: String, change: (Set<Permission>) -> Set<Permission>) = inWorld { world ->
        val before = WorldAuthority.local.current(world.cloudId)
        val player = PermissionEditor.players(world, before).firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (player == null) {
            say(Component.translatable("permalan.perms.unknown_player", name))
            return@inWorld
        }
        say(describe(player.name, PermissionEditor.edit(world, mapOf(player to change)).member(player.uuid)?.permissions.orEmpty()))
    }

    private fun list() = inWorld { world ->
        val permissions = WorldAuthority.local.refresh(world.backend, world.cloudId)
        if (permissions == null) {
            say(Component.translatable("permalan.perms.no_creator"))
            return@inWorld
        }
        say(Component.translatable("permalan.perms.creator", permissions.creator.name))
        if (permissions.members.isEmpty()) say(Component.translatable("permalan.perms.nobody"))
        for (member in permissions.members) say(describe(member.name, member.permissions))
    }

    private fun claim() = inWorld { world -> sayCreator(PermissionEditor.claim(world)) }

    private fun trustAgain() = inWorld { world -> sayCreator(PermissionEditor.trustAgain(world)) }

    private fun sayCreator(permissions: WorldPermissions?) = say(
        if (permissions == null) Component.translatable("permalan.perms.no_creator")
        else Component.translatable("permalan.perms.creator", permissions.creator.name),
    )

    private fun describe(name: String, permissions: Set<Permission>): Component =
        if (permissions.isEmpty()) {
            Component.translatable("permalan.perms.player_none", name)
        } else {
            Component.translatable(
                "permalan.perms.player",
                name,
                permissions.sorted().joinToString(", ") { Component.translatable("permalan.perms.${it.id}").string },
            )
        }

    private fun knownNames(): List<String> {
        val members = LocalAccess.cloudId()?.let { WorldAuthority.local.current(it) }?.members.orEmpty().map { it.name }
        return (members + onlineProfiles(Minecraft.getInstance()).mapNotNull { it.name }).distinct()
    }

    private fun hostOr(serverCommand: String, onHost: () -> Unit) {
        if (PermaLanClient.isLocalHost()) onHost() else runServerCommand(Minecraft.getInstance(), serverCommand)
    }

    /** The cloud is slow: off the game's thread, with any failure told in the chat. */
    private fun inWorld(action: (LocalAccess.World) -> Unit) {
        Thread({
            try {
                val world = LocalAccess.world()
                if (world == null) say(Component.translatable("permalan.perms.no_cloud")) else action(world)
            } catch (e: Exception) {
                PermaLan.LOG.warn("The world's permissions could not be read or changed", e)
                say(Component.translatable("permalan.perms.failed", e.message ?: e.javaClass.simpleName))
            }
        }, "PermaLAN-Perms").apply { isDaemon = true }.start()
    }

    private fun say(text: Component) = HostController.showChat(text)
}
