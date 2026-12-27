// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.BlockHook;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class ReplicaLevelChunkMixin {
    //? if >=1.21.5 {
    /*@Inject(method = "setBlockState", at = @At("RETURN"))
    private void permalan$changed(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
    *///?} else {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void permalan$changed(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> cir) {
    //?}
        BlockHook.Listener listener = BlockHook.listener;
        if (listener == null || cir.getReturnValue() == null) return;
        LevelChunk self = (LevelChunk) (Object) this;
        // Not the argument: placing a block can change it again before this call returns.
        if (self.getLevel() instanceof ServerLevel level) listener.changed(level, self, pos, self.getBlockState(pos));
    }
}
