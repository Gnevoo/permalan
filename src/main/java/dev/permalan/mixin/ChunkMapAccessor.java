// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
    @Accessor("visibleChunkMap")
    Long2ObjectLinkedOpenHashMap<ChunkHolder> permalan$chunks();

    @Invoker("getUpdatingChunkIfPresent")
    ChunkHolder permalan$chunk(long pos);

    @Invoker("save")
    boolean permalan$save(ChunkAccess chunk);

    /** To the current version, as when the chunk is loaded. */
    @Invoker("upgradeChunkTag")
    CompoundTag permalan$convert(CompoundTag chunk);
}
