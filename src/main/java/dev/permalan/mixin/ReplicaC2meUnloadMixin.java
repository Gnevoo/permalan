package dev.permalan.mixin;

import dev.permalan.replica.RegionHooks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** C2ME saves the chunks it unloads on threads of its own: they are gone from the world before they are stored. */
@Pseudo
@Mixin(targets = "com.ishland.c2me.rewrites.chunksystem.common.statuses.ReadFromDiskAsync", remap = false)
public abstract class ReplicaC2meUnloadMixin {
    @Inject(method = "asyncSave", at = @At("HEAD"), require = 0, remap = false)
    private void permalan$saving(@Coerce Object context, ChunkAccess chunk, CallbackInfoReturnable<?> cir) {
        ChunkAccess c = chunk instanceof ImposterProtoChunk wrapper ? wrapper.getWrapped() : chunk;
        if (c instanceof LevelChunk full && chunk.isUnsaved()) RegionHooks.onItsWay(full);
    }
}
