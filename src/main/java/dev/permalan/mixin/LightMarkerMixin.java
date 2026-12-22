package dev.permalan.mixin;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only before 1.20.2: see LightMarker. */
@Mixin(LevelLightEngine.class)
public class LightMarkerMixin {
    //? if <1.20.2 {
    /*@Inject(method = "setLightEnabled", at = @At("HEAD"), cancellable = true)
    private void permalan$marker(ChunkPos pos, boolean enabled, CallbackInfo ci) {
        if (pos instanceof dev.permalan.replica.LightMarker marker) {
            marker.reached.complete(null);
            ci.cancel();
        }
    }
    *///?}
}
