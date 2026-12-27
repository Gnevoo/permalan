// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;

/**
 * In 1.21 and 1.21.1 a world may never close: a chunk that cannot be stored yet goes back to the list it has just been
 * taken from, and the thread that keeps going through that list is the one it is waiting for. So each time only what was
 * there at the beginning is looked at. Minecraft 1.21.2 has put an end to it as well.
 */
@Mixin(ChunkMap.class)
public abstract class UnloadOnceMixin {
    //? if >=1.21 <1.21.2 {
    @Unique
    private int permalan$left = -1;

    @Inject(method = "processUnloads", at = @At("HEAD"), require = 0)
    private void permalan$begin(CallbackInfo ci) {
        permalan$left = -1;
    }

    @WrapOperation(method = "processUnloads", at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"), require = 0)
    private Object permalan$once(Queue<?> queue, Operation<Object> poll) {
        if (permalan$left < 0) permalan$left = queue.size();
        return permalan$left-- == 0 ? null : poll.call(queue);
    }
    //?}
}
