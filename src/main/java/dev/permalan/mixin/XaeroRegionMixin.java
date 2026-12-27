// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.File;

/** A region that was taken from the world is one like the others once it has been saved: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.map.region.MapRegion", remap = false)
public abstract class XaeroRegionMixin implements XaeroMaps.Filled {
    @Unique
    private static final byte permalan$FILLING = 1, permalan$FILLED = 2;

    @Unique
    private volatile byte permalan$state;

    @Inject(method = "isNormalMapData", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$likeOthers(CallbackInfoReturnable<Boolean> cir) {
        if (permalan$state == permalan$FILLED) cir.setReturnValue(true);
    }

    @Inject(method = "setResaving", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$saved(boolean resaving, CallbackInfo ci) {
        if (resaving || permalan$state != permalan$FILLING) return;
        permalan$state = permalan$FILLED;
        if (!XaeroMaps.filled(this)) permalan$state = 0;
    }

    /** What the maps know as the file of a region they also write to and delete. That is never one of the world's. */
    @Inject(method = "getRegionFile", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$notTheWorlds(CallbackInfoReturnable<File> cir) {
        if (XaeroMaps.isWorldFile(cir.getReturnValue()) && (permalan$state == permalan$FILLED || XaeroMaps.isMap(this))) cir.setReturnValue(null);
    }

    @Override
    public void permalan$filling() {
        permalan$state = permalan$FILLING;
    }
}
