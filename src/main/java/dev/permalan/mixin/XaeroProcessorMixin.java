// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A permanent world has the same map as a guest and as host: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.map.MapProcessor", remap = false)
public abstract class XaeroProcessorMixin {
    @Inject(method = "getMainId*", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$sameMap(CallbackInfoReturnable<String> cir) {
        String root = XaeroMaps.root(cir.getReturnValue());
        if (root != null && !root.equals(cir.getReturnValue())) cir.setReturnValue(root);
    }

    @Inject(method = "getLeafMapRegion", at = @At("HEAD"), require = 0, remap = false)
    private void permalan$wanted(int layer, int x, int z, boolean create, CallbackInfoReturnable<?> cir) {
        XaeroMaps.wanted(this, layer, x, z, create);
    }

    @Inject(method = "getLeafMapRegion", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$given(int layer, int x, int z, boolean create, CallbackInfoReturnable<?> cir) {
        XaeroMaps.given(cir.getReturnValue());
    }
}
