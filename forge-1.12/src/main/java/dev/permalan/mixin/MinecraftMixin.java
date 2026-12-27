// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.Minecraft;
import net.minecraft.world.WorldSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void permalan$onClientTick(CallbackInfo ci) {
        PermaLanClient.onClientTick();
    }

    /** The menu's button and the window's: the game closes after this, unless it is cancelled. */
    @Inject(method = "shutdown", at = @At("HEAD"), cancellable = true)
    private void permalan$onStop(CallbackInfo ci) {
        if (PermaLanClient.shouldDeferStop((Minecraft) (Object) this)) ci.cancel();
    }

    /** Worlds bound to a PermaLAN cloud go through the join flow however they are opened. New ones have settings. */
    @Inject(method = "launchIntegratedServer", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String folder, String name, WorldSettings settings, CallbackInfo ci) {
        if (settings == null && PermaLanClient.interceptOpenWorld(folder)) ci.cancel();
    }
}
