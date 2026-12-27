// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The maps get to know where the world is: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.map.file.worldsave.WorldDataHandler", remap = false)
public abstract class XaeroWorldDataMixin {
    @Inject(method = "prepareSingleplayer", at = @At("HEAD"), require = 0, remap = false)
    private void permalan$before(CallbackInfo ci) {
        XaeroMaps.preparing(true);
    }

    @Inject(method = "prepareSingleplayer", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$after(CallbackInfo ci) {
        XaeroMaps.preparing(false);
    }
}
