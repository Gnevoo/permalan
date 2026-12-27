// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import com.mojang.brigadier.suggestion.SuggestionProvider
import dev.hopline.compat.suggestMatching
import java.util.function.Predicate

// NeoForge 26.4 copies the client's commands when a world opens, and only accepts Minecraft's own kinds of
// requirement and suggestions in them: anything else throws there, and nobody gets into any world.

/** The requirement of a client command that shows up and runs only while [allowed]. */
@Suppress("UNCHECKED_CAST")
fun <S> clientRequirement(allowed: () -> Boolean): Predicate<S> =
    //? if neoforge && >=26.4 {
    /*net.minecraft.server.permissions.PermissionProviderCheck<net.minecraft.server.permissions.PermissionSetSupplier>(
        object : net.minecraft.server.permissions.PermissionCheck {
            override fun check(permissions: net.minecraft.server.permissions.PermissionSet): Boolean = allowed()

            // Client commands are never sent or saved
            override fun codec(): com.mojang.serialization.MapCodec<out net.minecraft.server.permissions.PermissionCheck> =
                com.mojang.serialization.MapCodec.unit(this)
        },
    ) as Predicate<S>
    *///?} else
    Predicate { allowed() }

/** Completes an argument of a client command with the matching ones of [names]. */
@Suppress("UNCHECKED_CAST")
fun <S> clientSuggestions(names: () -> Iterable<String>): SuggestionProvider<S> =
    //? if neoforge && >=26.4 {
    /*// NeoForge answers this kind itself, by asking the client command again
    object : net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion {
        override fun generate(
            context: com.mojang.brigadier.context.CommandContext<out net.minecraft.commands.suggestions.SuggestionContext>,
            builder: com.mojang.brigadier.suggestion.SuggestionsBuilder,
        ) = suggestMatching(names(), builder)

        override fun generate(
            server: net.minecraft.server.MinecraftServer,
            context: com.mojang.brigadier.context.CommandContext<out net.minecraft.commands.suggestions.SuggestionContext>,
            builder: com.mojang.brigadier.suggestion.SuggestionsBuilder,
        ) = suggestMatching(names(), builder)
    }.toBrigadier<Any>() as SuggestionProvider<S>
    *///?} else
    SuggestionProvider { _, builder -> suggestMatching(names(), builder) }
