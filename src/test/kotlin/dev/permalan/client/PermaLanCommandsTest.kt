// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

//? if neoforge && >=26.4 {
/*import com.mojang.brigadier.tree.ArgumentCommandNode
import com.mojang.brigadier.tree.CommandNode
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.suggestions.AskServer
import net.minecraft.commands.suggestions.CustomSuggestion
import net.minecraft.server.permissions.PermissionProviderCheck
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** What NeoForge 26.4 demands of client commands: with anything else, no world opens. */
class PermaLanCommandsTest {
    @Test
    fun `every part of the command has a requirement and suggestions that NeoForge can copy`() {
        val byDefault = Commands.literal("test").requirement
        val nodes = ArrayList<CommandNode<CommandSourceStack>>()
        fun collect(node: CommandNode<CommandSourceStack>) {
            nodes += node
            node.children.forEach(::collect)
        }
        collect(PermaLanCommands.tree<CommandSourceStack>().build())

        assertTrue(nodes.size > 15)
        for (node in nodes) {
            assertTrue(node.requirement === byDefault || node.requirement is PermissionProviderCheck<*>, "${node.name}: ${node.requirement}")
            if (node is ArgumentCommandNode<CommandSourceStack, *>) {
                val suggestions = node.customSuggestions ?: continue
                assertNotEquals(AskServer.TYPE, CustomSuggestion.unwrapOrThrow(suggestions).serializable().type(), node.name)
            }
        }
    }
}
*///?}
