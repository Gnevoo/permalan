package dev.permalan.mixin;

import dev.permalan.replica.gen.GenTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelLightEngine.class)
public abstract class GenLevelLightEngineMixin {
    @Inject(method = "getRawBrightness", at = @At("RETURN"), cancellable = true)
    private void permalan$light(BlockPos pos, int darken, CallbackInfoReturnable<Integer> cir) {
        if (GenTrace.on()) cir.setReturnValue(GenTrace.light(cir.getReturnValue()));
    }
}
