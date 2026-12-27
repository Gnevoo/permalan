// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.gen.GenTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

//? if >=26.3 {
/*@Mixin(net.minecraft.world.level.levelgen.placement.FeaturePlacer.class)
public abstract class GenPlacedFeatureMixin {
    @Inject(method = "placeWithBiomeCheck", at = @At("HEAD"))
    private void permalan$start(PlacedFeature feature, RandomSource rnd, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (GenTrace.on()) GenTrace.mark("other");
    }

    @Inject(method = "placeWithBiomeCheck", at = @At("RETURN"))
    private void permalan$end(PlacedFeature feature, RandomSource rnd, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (GenTrace.on()) permalan$mark(feature);
    }
*///?} else {
@Mixin(PlacedFeature.class)
public abstract class GenPlacedFeatureMixin {
    @Inject(method = "placeWithBiomeCheck", at = @At("HEAD"))
    private void permalan$start(WorldGenLevel level, ChunkGenerator gen, RandomSource rnd, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (GenTrace.on()) GenTrace.mark("other");
    }

    @Inject(method = "placeWithBiomeCheck", at = @At("RETURN"))
    private void permalan$end(WorldGenLevel level, ChunkGenerator gen, RandomSource rnd, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (GenTrace.on()) permalan$mark((PlacedFeature) (Object) this);
    }
//?}

    @Unique
    private static void permalan$mark(PlacedFeature feature) {
        //? if >=1.21.2 {
        /*var id = GenTrace.level().registryAccess().lookupOrThrow(Registries.PLACED_FEATURE).getKey(feature);
        *///?} else {
        var id = GenTrace.level().registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getKey(feature);
        //?}
        // Mods place features that are not in the registry; the class is the best name for them.
        GenTrace.mark(id == null ? "?" + feature.feature().value().getClass().getName() : id.toString());
    }
}
