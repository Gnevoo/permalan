// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * When the player leaves a server, Carpet closes everything it has for a world of this computer. On the way from the
 * old host's world to one's own that is the new one, which already runs.
 */
@Pseudo
@Mixin(targets = "carpet.network.CarpetClient", remap = false)
public abstract class CarpetLeavingMixin {
    @Shadow
    private static boolean isServerCarpet;

    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void permalan$keepsOwn(CallbackInfo ci) {
        if (!Seamless.getChangesToOwn()) return;
        isServerCarpet = false;
        ci.cancel();
    }
}
