// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerStopMixin {

    @Inject(method = "stopServer", at = @At("TAIL"))
    private void permalan$onStopServer(CallbackInfo ci) {
        if ((Object) this instanceof IntegratedServer) {
            PermaLanClient.onServerStopped((IntegratedServer) (Object) this);
        }
    }
}
