// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.FarHorizon;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What it has asked the old host for and will not get any more. See {@link FarHorizon#unanswered}. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.multiplayer.client.AbstractFullDataNetworkRequestQueue", remap = false)
public abstract class FarHorizonRequestsMixin {
    @Inject(method = "startClosingAsync", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$nobodyAnswers(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        FarHorizon.unanswered(cir.getReturnValue());
    }
}
