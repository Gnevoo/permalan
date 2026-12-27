// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.Rings;
import dev.permalan.replica.RingsAhead;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link RingsAhead}. */
@Mixin(ChunkGeneratorStructureState.class)
public abstract class RingsMixin implements Rings {
    @Shadow
    @Final
    private Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> ringPositions;

    @Shadow
    @Final
    private long concentricRingsSeed;

    @Shadow
    public abstract List<Holder<StructureSet>> possibleStructureSets();

    @Unique
    private Map<String, List<ChunkPos>> permalan$rings = Map.of();

    @Override
    public void permalan$known(Map<String, List<ChunkPos>> rings) {
        permalan$rings = Map.copyOf(rings);
    }

    @Override
    public Map<String, List<ChunkPos>> permalan$found() {
        Map<String, List<ChunkPos>> found = new HashMap<>();
        for (Holder<StructureSet> set : possibleStructureSets()) {
            if (!(set.value().placement() instanceof ConcentricRingsStructurePlacement rings)) continue;
            CompletableFuture<List<ChunkPos>> places = ringPositions.get(rings);
            if (places == null || !places.isDone() || places.isCompletedExceptionally()) continue;
            found.put(RingsAhead.name(set, rings, concentricRingsSeed), places.join());
        }
        return found;
    }

    @Inject(method = "generateRingPositions", at = @At("HEAD"), cancellable = true)
    private void permalan$places(Holder<StructureSet> set, ConcentricRingsStructurePlacement rings, CallbackInfoReturnable<CompletableFuture<List<ChunkPos>>> cir) {
        if (permalan$rings.isEmpty()) return;
        String name = RingsAhead.name(set, rings, concentricRingsSeed);
        List<ChunkPos> known = permalan$rings.get(name);
        if (known == null) RingsAhead.missing(name, permalan$rings.keySet());
        else cir.setReturnValue(CompletableFuture.completedFuture(known));
    }
}
