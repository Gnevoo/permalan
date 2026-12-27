// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MinecraftServer.class)
public interface MinecraftServerAccessor {
    @Accessor("storageSource")
    LevelStorageSource.LevelStorageAccess getStorageSource();

    @Accessor("running")
    void permalan$running(boolean running);

    /** The levels and nothing else: loading the area around the spawn point as well would generate chunks. */
    //? if >=1.21.9 {
    /*@org.spongepowered.asm.mixin.gen.Invoker("createLevels")
    void permalan$createLevels();
    *///?} else {
    @org.spongepowered.asm.mixin.gen.Invoker("createLevels")
    void permalan$createLevels(net.minecraft.server.level.progress.ChunkProgressListener listener);
    //?}
}
