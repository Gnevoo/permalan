// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Distant Horizons has one world at a time. As soon as the next host's server starts, that is the new one, and there is
 * nothing of the old one left to draw; and when the player leaves the old one, it would close the new one.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.api.internal.ClientApi", remap = false)
public abstract class FarHorizonMixin {
    @Inject(method = {"renderLods", "renderDeferredLodsForShaders", "renderFadeOpaque", "renderFadeTransparent"}, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$notTheOld(CallbackInfo ci) {
        if (Seamless.getOpensOwn()) ci.cancel();
    }

    @Inject(method = "onClientOnlyDisconnected", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$keepsOwn(CallbackInfo ci) {
        if (Seamless.getChangesToOwn()) ci.cancel();
    }
}
