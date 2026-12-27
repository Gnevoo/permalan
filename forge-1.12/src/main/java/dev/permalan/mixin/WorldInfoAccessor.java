// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.storage.WorldInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets PermaLAN drop the host player stored in level.dat of a permanent world. */
@Mixin(WorldInfo.class)
public interface WorldInfoAccessor {
    @Accessor("playerTag")
    void permalan$setLoadedPlayerTag(NBTTagCompound tag);
}
