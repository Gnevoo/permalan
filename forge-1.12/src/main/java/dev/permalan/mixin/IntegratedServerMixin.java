// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void permalan$onCreated(CallbackInfo ci) {
        PermaLanClient.onIntegratedServerCreated((IntegratedServer) (Object) this);
    }

    /** level.dat is read here, long after the server object was created. */
    @Inject(method = "loadAllWorlds", at = @At("RETURN"))
    private void permalan$onWorldsLoaded(CallbackInfo ci) {
        PermaLanClient.onWorldsLoaded((IntegratedServer) (Object) this);
    }

    /** It returns the port, or null when it could not be opened. */
    @Inject(method = "shareToLAN", at = @At("RETURN"))
    private void permalan$onShareToLan(GameType type, boolean cheats, CallbackInfoReturnable<String> cir) {
        String port = cir.getReturnValue();
        if (port != null) PermaLanClient.onLanOpened((IntegratedServer) (Object) this, Integer.parseInt(port));
    }
}
