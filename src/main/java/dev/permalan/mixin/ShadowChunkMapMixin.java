package dev.permalan.mixin;

import dev.permalan.replica.ShadowServer;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21 {
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?}

/**
 * Minecraft closes the game when a chunk cannot be generated. In a shadow world that only costs the copy: a mod may
 * fail because its server never started or, when the host has just gone, because the host's settings are gone too.
 */
@Mixin(ChunkMap.class)
public abstract class ShadowChunkMapMixin {
    //? if >=1.21 {
    @Shadow
    @Final
    ServerLevel level;

    @ModifyArg(method = "applyStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/CrashReport;forThrowable(Ljava/lang/Throwable;Ljava/lang/String;)Lnet/minecraft/CrashReport;"), index = 0)
    private Throwable permalan$failed(Throwable cause) {
        ShadowServer.failed(level.getServer(), cause);
        return cause;
    }

    @Inject(method = "applyStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/CrashReport;forThrowable(Ljava/lang/Throwable;Ljava/lang/String;)Lnet/minecraft/CrashReport;", shift = At.Shift.AFTER), cancellable = true)
    private void permalan$noCrash(CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (ShadowServer.isShadow(level.getServer())) cir.setReturnValue(new CompletableFuture<>());
    }

    @Inject(method = "applyStep", at = @At("RETURN"), cancellable = true)
    private void permalan$noLateCrash(CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (ShadowServer.isShadow(level.getServer())) cir.setReturnValue(ShadowServer.guarded(level.getServer(), cir.getReturnValue()));
    }
    //?}
}
