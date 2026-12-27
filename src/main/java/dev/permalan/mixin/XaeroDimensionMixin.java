// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Some regions of a map come from the world: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.map.world.MapDimension", remap = false)
public abstract class XaeroDimensionMixin {
    @Inject(method = "isUsingWorldSave", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$fromWorld(CallbackInfoReturnable<Boolean> cir) {
        if (XaeroMaps.isFromWorld()) cir.setReturnValue(true);
    }
}
