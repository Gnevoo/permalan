// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.RegionHooks;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The moment a chunk is taken from the world. Since 1.21.2, and with C2ME, it is turned into data on another thread. */
@Mixin(ChunkMap.class)
public abstract class ReplicaChunkSaveMixin {
    @Inject(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z", at = @At("HEAD"), require = 0)
    private void permalan$saving(ChunkAccess chunk, CallbackInfoReturnable<Boolean> cir) {
        RegionHooks.saving(chunk, false);
    }

    @Inject(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z", at = @At("RETURN"), require = 0)
    private void permalan$saved(ChunkAccess chunk, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue()) RegionHooks.notSaved(chunk);
    }
}
