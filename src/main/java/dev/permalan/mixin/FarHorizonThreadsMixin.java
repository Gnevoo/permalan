package dev.permalan.mixin;

import dev.permalan.compat.FarHorizon;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link FarHorizon}. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.util.threading.PriorityTaskPicker$Executor", remap = false)
public abstract class FarHorizonThreadsMixin {
    /** It looks at the same threads in between, for a moment. */
    @Unique
    private boolean permalan$asks;

    @Inject(method = "awaitTermination", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$worksMeanwhile(long time, TimeUnit unit, CallbackInfoReturnable<Boolean> cir) {
        if (permalan$asks) return;
        permalan$asks = true;
        try {
            Boolean ended = FarHorizon.ended((ExecutorService) this, time, unit);
            if (ended != null) cir.setReturnValue(ended);
        } finally {
            permalan$asks = false;
        }
    }
}
