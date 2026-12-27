// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What is not on the map yet comes from the world, and is kept with the rest: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.map.file.MapSaveLoad", remap = false)
public abstract class XaeroSaveLoadMixin {
    @Inject(method = "detectRegions", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$detected(int attempts, CallbackInfo ci) {
        XaeroMaps.detected(this);
    }

    @ModifyConstant(method = "getNormalFile", constant = @Constant(stringValue = "cm$converted"), require = 0, remap = false)
    private String permalan$converted(String original) {
        return XaeroMaps.converted(original);
    }
}
