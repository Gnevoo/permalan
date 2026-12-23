package dev.permalan.mixin;

import dev.permalan.replica.RingsAhead;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
//? if !forge {
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import org.spongepowered.asm.mixin.injection.At;
//?}

/** See {@link RingsAhead}. */
@Mixin(ServerLevel.class)
public abstract class RingsLevelMixin {
    //? if !forge {
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;ensureStructuresGenerated()V"))
    private void permalan$rings(ChunkGeneratorStructureState state, Operation<Void> generate) {
        RingsAhead.fill((ServerLevel) (Object) this, state);
        generate.call(state);
    }
    //?}
}
