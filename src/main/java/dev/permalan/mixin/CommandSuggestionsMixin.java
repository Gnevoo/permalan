// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
//? if <1.16 || (<1.18 && forge) {
/*import com.mojang.brigadier.CommandDispatcher;
import dev.permalan.client.PermaLanCommands;
import net.minecraft.commands.SharedSuggestionProvider;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/** Completes `/permalan` in the chat box where it is read from what the player sends. */
@Mixin(ClientPacketListener.class)
public abstract class CommandSuggestionsMixin {
    //? if <1.16 || (<1.18 && forge) {
    /*@Shadow private CommandDispatcher<SharedSuggestionProvider> commands;

    @Inject(method = "handleCommands", at = @At("TAIL"))
    private void permalan$addCommand(CallbackInfo ci) {
        commands.register(PermaLanCommands.tree());
    }
    *///?}
}
