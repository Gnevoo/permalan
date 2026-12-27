// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.nbt.CompoundTag;
//? if >=1.16
import net.minecraft.world.level.storage.PrimaryLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets PermaLAN drop the host player stored in level.dat of a permanent world. */
@Mixin(/*? if >=1.16 {*/PrimaryLevelData/*?} else {*//*net.minecraft.world.level.storage.LevelData*//*?}*/.class)
public interface PrimaryLevelDataAccessor {
    //? if >=26.1 {
    /*@Mutable
    @Accessor("singlePlayerUUID")
    void permalan$setSinglePlayerUUID(java.util.UUID uuid);
    *///?} else {
    @Mutable
    @Accessor("loadedPlayerTag")
    void permalan$setLoadedPlayerTag(CompoundTag tag);
    //?}
}
