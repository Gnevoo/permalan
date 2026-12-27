// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.gen.GenHooks;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
public abstract class GenChunkGeneratorMixin {
    @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
    private void permalan$start(WorldGenLevel level, ChunkAccess chunk, StructureManager structures, CallbackInfo ci) {
        GenHooks.decorationStart(level, chunk);
    }

    @Inject(method = "applyBiomeDecoration", at = @At("RETURN"))
    private void permalan$end(WorldGenLevel level, ChunkAccess chunk, StructureManager structures, CallbackInfo ci) {
        GenHooks.decorationEnd(level, chunk);
    }
}
