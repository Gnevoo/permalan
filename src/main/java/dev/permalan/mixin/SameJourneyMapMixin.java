// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.SameWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.File;
import net.minecraft.client.Minecraft;

/** See {@link SameWorld}. */
@Pseudo
@Mixin(targets = "journeymap.client.io.FileHandler", remap = false)
public abstract class SameJourneyMapMixin {
    @Inject(method = "getJMWorldDirForWorldId", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private static void permalan$sameWorld(Minecraft mc, String number, CallbackInfoReturnable<File> cir) {
        File same = SameWorld.journeyMap(cir.getReturnValue(), number);
        if (same != null && !same.equals(cir.getReturnValue())) cir.setReturnValue(same);
    }
}
