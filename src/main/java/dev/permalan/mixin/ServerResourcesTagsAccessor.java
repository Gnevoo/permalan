// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.ReloadableServerResources;
import org.spongepowered.asm.mixin.Mixin;

/** The tags of the game's own registries that came with a world's data. */
@Mixin(ReloadableServerResources.class)
public interface ServerResourcesTagsAccessor {
    //? if >=1.21.2 {
    /*@org.spongepowered.asm.mixin.gen.Accessor("postponedTags")
    java.util.List<net.minecraft.core.Registry.PendingTags<?>> permalan$tags();
    *///?}
}
