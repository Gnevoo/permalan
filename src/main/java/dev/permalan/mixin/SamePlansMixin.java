// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.SameWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link SameWorld}. */
@Pseudo
@Mixin(targets = "fi.dy.masa.malilib.util.StringUtils", remap = false)
public abstract class SamePlansMixin {
    @Inject(method = "getWorldOrServerName*", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private static void permalan$sameWorld(CallbackInfoReturnable<String> cir) {
        String same = SameWorld.plans(cir.getReturnValue());
        if (same != null && !same.equals(cir.getReturnValue())) cir.setReturnValue(same);
    }
}
