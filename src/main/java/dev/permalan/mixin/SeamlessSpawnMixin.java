// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
//? if <1.20.5 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Seamless;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/**
 * Up to 1.20.4 a world does not open before the 441 chunks around its spawn are loaded, which takes several seconds and
 * where perhaps nobody is. Players who are waiting for the next host go first: those chunks are asked for once everybody
 * has had the time to get in, or they would be in the way of the ones the players see.
 */
@Mixin(MinecraftServer.class)
public abstract class SeamlessSpawnMixin {
    //? if <1.20.5 {
    /*// Other mods shorten this wait too: without ours the world opens later, and that is all.
    @Unique private static final int permalan$AFTER = 200;
    @Unique private int permalan$spawnAt;

    @Shadow public abstract ServerLevel overworld();
    @Shadow public abstract int getTickCount();

    @WrapOperation(method = "prepareLevels", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;addRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V"))
    private void permalan$later(ServerChunkCache chunks, TicketType<Object> type, ChunkPos at, int distance, Object key, Operation<Void> ask) {
        if (Seamless.getOpensOwn()) permalan$spawnAt = getTickCount() + permalan$AFTER;
        else ask.call(chunks, type, at, distance, key);
    }

    @WrapOperation(method = "prepareLevels", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getTickingGenerated()I"))
    private int permalan$loaded(ServerChunkCache chunks, Operation<Integer> loaded) {
        return Seamless.getOpensOwn() ? 441 : loaded.call(chunks);
    }

    @Inject(method = "tickServer", at = @At("TAIL"))
    private void permalan$spawn(BooleanSupplier hasTime, CallbackInfo ci) {
        if (permalan$spawnAt == 0 || getTickCount() < permalan$spawnAt) return;
        permalan$spawnAt = 0;
        ServerLevel level = overworld();
        level.getChunkSource().addRegionTicket(TicketType.START, new ChunkPos(level.getSharedSpawnPos()), 11, Unit.INSTANCE);
    }
    *///?}
}
