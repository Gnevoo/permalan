// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerChunkCache;
//? if >=1.20.5 {
import net.minecraft.world.level.chunk.status.ChunkStatus;
//?} else
//import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ServerChunkCache.class)
public interface ServerChunkCacheAccessor {
    /** Unlike getChunkFuture, does not wait for the chunk when called on the server's thread. */
    @Invoker("getChunkFutureMainThread")
    CompletableFuture<?> permalan$request(int x, int z, ChunkStatus status, boolean create);
}
