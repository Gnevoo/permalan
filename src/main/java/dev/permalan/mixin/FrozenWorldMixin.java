// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
//? if <1.20.3 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.HandoffHost;
import java.util.function.BooleanSupplier;
import net.minecraft.server.ServerFunctionManager;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.injection.At;
*///?}

/** What /tick freeze does since 1.20.3: once the next host has the last changes, nothing more may happen in this world. */
@Mixin(MinecraftServer.class)
public abstract class FrozenWorldMixin {
    //? if <1.20.3 {
    /*@WrapOperation(method = "tickChildren", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;tick(Ljava/util/function/BooleanSupplier;)V"))
    private void permalan$still(ServerLevel level, BooleanSupplier hasTime, Operation<Void> tick) {
        if (HandoffHost.isStill((MinecraftServer) (Object) this)) level.getChunkSource().tick(hasTime, false);
        else tick.call(level, hasTime);
    }

    @WrapOperation(method = "tickChildren", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/ServerFunctionManager;tick()V"))
    private void permalan$noFunctions(ServerFunctionManager functions, Operation<Void> tick) {
        if (!HandoffHost.isStill((MinecraftServer) (Object) this)) tick.call(functions);
    }
    *///?}
}
