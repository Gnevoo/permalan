// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftServer.class)
public abstract class ServerSaveMixin {

    //? if >=1.18 {
    @Inject(method = "saveEverything(ZZZ)Z", at = @At("RETURN"))
    //?} else if >=1.14 {
    /*@Inject(method = "saveAllChunks(ZZZ)Z", at = @At("RETURN")) // the players are saved just before
    *///?}
    //? if >=1.14 {
    private void permalan$onSaveEverything(
        boolean suppressLog,
        boolean flush,
        boolean force,
        CallbackInfoReturnable<Boolean> cir
    ) {
        //? if <1.18
        /*if (!((MinecraftServer) (Object) this).isRunning()) return; // the save of stopServer has its own hook*/
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            PermaLanClient.onServerSaved((MinecraftServer) (Object) this, suppressLog, flush, force);
        }
    }
    //?} else {
    /*// The players are saved just before. While a copy is being made nothing is saved, and it says nothing.
    @Inject(method = "saveAllChunks(Z)V", at = @At("RETURN"))
    private void permalan$onSaveEverything(boolean suppressLog, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        if (!server.isRunning()) return; // the save of stopServer has its own hook
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            if (level.noSave) return;
        }
        PermaLanClient.onServerSaved(server, suppressLog, false, false);
    }
    *///?}
}
