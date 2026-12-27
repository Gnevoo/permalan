// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.FarHorizon;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link FarHorizon}. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.util.threading.PriorityTaskPicker$Executor", remap = false)
public abstract class FarHorizonThreadsMixin {
    @Inject(method = "awaitTermination", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$worksMeanwhile(long time, TimeUnit unit, CallbackInfoReturnable<Boolean> cir) {
        Boolean ended = FarHorizon.ended((ExecutorService) this, time, unit);
        if (ended != null) cir.setReturnValue(ended);
    }
}
