// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21.2 {
/*import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.gen.Accessor;
*///?}

/** What the world's data still has to write: the game no longer waits for it when it saves. */
//? if >=26.1 {
/*@Mixin(net.minecraft.world.level.storage.SavedDataStorage.class)
*///?} else
@Mixin(net.minecraft.world.level.storage.DimensionDataStorage.class)
public interface SavedDataWritesAccessor {
    //? if >=1.21.2 {
    /*@Accessor("pendingWriteFuture")
    CompletableFuture<?> permalan$pending();
    *///?}
}
