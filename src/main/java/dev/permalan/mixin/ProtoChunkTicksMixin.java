// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.world.ticks.ProtoChunkTicks;
import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21.2 {
/*import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.ticks.SavedTick;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}

/**
 * Since 1.21.2 a chunk is written on another thread, and one that is still being generated hands over its own list of
 * ticks. If its decoration goes on meanwhile the game closes with a ConcurrentModificationException. It is Minecraft's
 * bug, but the copy for the next host has many more of these chunks saved than Minecraft does by itself.
 */
@Mixin(ProtoChunkTicks.class)
public abstract class ProtoChunkTicksMixin<T> {
    //? if >=1.21.2 {
    /*@Inject(method = "pack", at = @At("RETURN"), cancellable = true)
    private void permalan$copy(long time, CallbackInfoReturnable<List<SavedTick<T>>> cir) {
        cir.setReturnValue(new ArrayList<>(cir.getReturnValue()));
    }
    *///?}
}
