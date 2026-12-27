// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MinecraftServer.class)
public interface MinecraftServerAccessor {
    // Before 1.16 the server has getters for all this.
    //? if >=1.16 {
    @Accessor("storageSource")
    LevelStorageSource.LevelStorageAccess getStorageSource();
    //?}
}
