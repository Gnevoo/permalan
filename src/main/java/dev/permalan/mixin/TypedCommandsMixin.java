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
*///?} else if (forge && >=1.19) || (neoforge && <1.21.2) {
/*import dev.permalan.client.PermaLanCommands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Style;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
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
    *///?} else if (forge && >=1.19) || (neoforge && <1.21.2) {
    /*// These loaders run the client commands that are typed, but send the clicked ones to the server.
    @Inject(method = "handleComponentClicked", at = @At("HEAD"), cancellable = true)
    private void permalan$clickedCommand(Style style, CallbackInfoReturnable<Boolean> cir) {
        ClickEvent click = style == null || Screen.hasShiftDown() ? null : style.getClickEvent();
        if (click == null || click.getAction() != ClickEvent.Action.RUN_COMMAND) return;
        if (PermaLanCommands.run(click.getValue())) cir.setReturnValue(true);
    }
    *///?}
}
