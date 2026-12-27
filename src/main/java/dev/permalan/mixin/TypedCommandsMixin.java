// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
//? if <1.16 {
/*import dev.permalan.client.PermaLanCommands;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/** Stands in for client commands, which the Fabric API has from Minecraft 1.16 on. */
@Mixin(Screen.class)
public abstract class TypedCommandsMixin {
    //? if <1.16 {
    /*@Inject(method = "sendMessage(Ljava/lang/String;Z)V", at = @At("HEAD"), cancellable = true)
    private void permalan$clientCommand(String message, boolean addToHistory, CallbackInfo ci) {
        if (!PermaLanCommands.run(message)) return;
        if (addToHistory) Minecraft.getInstance().gui.getChat().addRecentChat(message);
        ci.cancel();
    }
    *///?}
}
