// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.replica.gen.GenHooks;
import dev.permalan.replica.gen.GenTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructureStart.class)
public abstract class GenStructureStartMixin {
    @Shadow
    public abstract Structure getStructure();

    @WrapOperation(method = "placeInChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"))
    private void permalan$piece(StructurePiece piece, WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk, BlockPos pos, Operation<Void> place) {
        try {
            place.call(piece, level, structures, generator, random, box, chunk, pos);
        } catch (RuntimeException e) {
            if (!GenHooks.forgives(e)) throw e;
        }
    }

    @Inject(method = "placeInChunk", at = @At("RETURN"))
    private void permalan$placed(CallbackInfo ci) {
        if (!GenTrace.on()) return;
        //? if >=1.21.2 {
        /*var id = GenTrace.level().registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(getStructure());
        *///?} else {
        var id = GenTrace.level().registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(getStructure());
        //?}
        GenTrace.mark("structure:" + id);
    }
}
