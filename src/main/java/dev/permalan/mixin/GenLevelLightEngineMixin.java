// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.gen.GenTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** After Starlight, ScalableLux and Moonrise, which replace the method: on equal terms the game would not start. */
@Mixin(value = LevelLightEngine.class, priority = 1500)
public abstract class GenLevelLightEngineMixin {
    @Inject(method = "getRawBrightness", at = @At("RETURN"), cancellable = true)
    private void permalan$light(BlockPos pos, int darken, CallbackInfoReturnable<Integer> cir) {
        if (GenTrace.on()) cir.setReturnValue(GenTrace.light(cir.getReturnValue()));
    }
}
