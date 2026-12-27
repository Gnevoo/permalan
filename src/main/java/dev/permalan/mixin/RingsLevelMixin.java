// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.replica.RingsAhead;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** See {@link RingsAhead}. */
@Mixin(ServerLevel.class)
public abstract class RingsLevelMixin {
    @Shadow
    @Final
    private ServerChunkCache chunkSource;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;ensureStructuresGenerated()V"))
    private void permalan$rings(ChunkGeneratorStructureState state, Operation<Void> generate) {
        RingsAhead.fill((ServerLevel) (Object) this, chunkSource.getGenerator(), state);
        generate.call(state);
    }
}
