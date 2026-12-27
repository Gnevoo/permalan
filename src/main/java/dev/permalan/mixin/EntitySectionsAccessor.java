// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.function.Consumer;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PersistentEntitySectionManager.class)
public interface EntitySectionsAccessor {
    @Accessor("permanentStorage")
    EntityPersistentStorage<?> permalan$storage();

    @Invoker("getAllChunksToSave")
    LongSet permalan$columns();

    /** Writes the creatures of one column, as Minecraft does now and then. */
    @Invoker("storeChunkSections")
    boolean permalan$store(long column, Consumer<?> each);
}
