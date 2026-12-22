package dev.permalan.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MinecraftServer.class)
public interface MinecraftServerAccessor {
    @Accessor("storageSource")
    LevelStorageSource.LevelStorageAccess getStorageSource();

    /** The levels and nothing else: loading the area around the spawn point as well would generate chunks. */
    //? if >=1.21.9 {
    /*@org.spongepowered.asm.mixin.gen.Invoker("createLevels")
    void permalan$createLevels();
    *///?} else {
    @org.spongepowered.asm.mixin.gen.Invoker("createLevels")
    void permalan$createLevels(net.minecraft.server.level.progress.ChunkProgressListener listener);
    //?}
}
