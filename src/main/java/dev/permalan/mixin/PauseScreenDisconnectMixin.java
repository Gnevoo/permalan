// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ActiveJoin;
import dev.permalan.handoff.HandoffHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=1.21.9 {
/*@Mixin(net.minecraft.client.Minecraft.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "disconnectFromWorld", at = @At("HEAD"), cancellable = true)
*///?} else {
@Mixin(PauseScreen.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "onDisconnect()V", at = @At("HEAD"), cancellable = true)
//?}
    private void permalan$onDisconnect(CallbackInfo ci) {
        // The host may first pass the game on to the next one; that leaves the world by itself at the end.
        if (HandoffHost.tryLeave(Minecraft.getInstance(), false)) {
            ci.cancel();
            return;
        }
        ActiveJoin.clear();
    }
}
