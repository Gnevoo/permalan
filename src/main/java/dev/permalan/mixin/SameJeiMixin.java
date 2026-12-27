// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.SameWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.file.Path;
import java.util.Optional;

/** See {@link SameWorld}. */
@Pseudo
@Mixin(targets = "mezz.jei.common.util.ServerConfigPathUtil", remap = false)
public abstract class SameJeiMixin {
    @Inject(method = "getWorldPath", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private static void permalan$sameWorld(Path base, CallbackInfoReturnable<Optional<Path>> cir) {
        Optional<Path> same = SameWorld.jei(cir.getReturnValue());
        if (same != null && !same.equals(cir.getReturnValue())) cir.setReturnValue(same);
    }
}
