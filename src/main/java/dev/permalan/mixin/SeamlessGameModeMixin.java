// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link Seamless}: here the game would find out that the connection is gone, and leave the world. */
@Mixin(MultiPlayerGameMode.class)
public abstract class SeamlessGameModeMixin {

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void permalan$alone(CallbackInfo ci) {
        if (Seamless.isOn() || dev.permalan.handoff.HostLoss.isCutOff()) ci.cancel();
    }
}
