// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link Seamless}. The first call comes from the network's thread and does nothing. */
@Mixin(ClientPacketListener.class)
public abstract class SeamlessJoinMixin {

    @Inject(method = "handleLogin", at = @At("HEAD"))
    private void permalan$arrived(ClientboundLoginPacket packet, CallbackInfo ci) {
        Seamless.arrived(Minecraft.getInstance());
    }

    //? if >=1.20.5 {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void permalan$almost(CallbackInfo ci) {
        Seamless.almost(Minecraft.getInstance());
    }
    //?}
}
