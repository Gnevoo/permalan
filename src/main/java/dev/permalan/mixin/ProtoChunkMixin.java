// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.world.level.chunk.ProtoChunk;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.4 {
/*import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}

/**
 * Minecraft 26.4 computes the biomes of chunks of an earlier version again. When one is done it first forgets that it
 * was a finished chunk and then notes that it is one again. A neighbour that asks for a biome in between, on another
 * thread, closes the game: "Asking for biomes before we have biomes". The next host opens many of them at once.
 */
@Mixin(ProtoChunk.class)
//? if >=26.4 {
/*public abstract class ProtoChunkMixin extends ChunkAccess {
    @Shadow
    private volatile ChunkStatus status;

    private ProtoChunkMixin() {
        super(null, null, null, null, 0L, null, null);
    }

    @Inject(method = "updateRetroGenStatus", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ProtoChunk;setRetroGen(Lnet/minecraft/world/level/levelgen/RetroGen;)V"))
    private void permalan$noteFirst(ChunkStatus done, CallbackInfoReturnable<ChunkStatus> cir) {
        status = getRetroGen().getNextStatus(done);
    }

    // Whoever gets here has seen the chunk without the one and before the other: by now the status is there.
    @Inject(method = "getBiome", at = @At(value = "NEW", target = "java/lang/IllegalStateException"), cancellable = true)
    private void permalan$lookAgain(int x, int y, int z, CallbackInfoReturnable<Holder<Biome>> cir) {
        if (status.isOrAfter(ChunkStatus.BIOMES)) cir.setReturnValue(super.getBiome(x, y, z));
    }
}
*///?} else
public abstract class ProtoChunkMixin {}
