// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.mc.ChunkQueue;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Map;
import java.util.Set;

@Mixin(AnvilChunkLoader.class)
public abstract class AnvilChunkLoaderMixin implements ChunkQueue {
    @Shadow @Final private Map<ChunkPos, NBTTagCompound> chunksToSave;

    @Override
    public int permalan$waiting() {
        return chunksToSave.size();
    }

    /**
     * Vanilla forgets a chunk that is saved while its previous save is being written: in the last save of a world, what
     * changed in it since then is lost for everyone. It can wait its turn instead, since the one being written has
     * already left the queue.
     */
    @Redirect(method = "addChunkToPending", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z", remap = false))
    private boolean permalan$keepNewerSave(Set<?> beingSaved, Object chunk) {
        return false;
    }
}
