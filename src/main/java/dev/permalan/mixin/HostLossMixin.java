// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.HostLoss;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link HostLoss}. Not at the very beginning: there mods are told that the connection has ended. */
//? if >=1.20.5 {
@Mixin(net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl.class)
//?} else
//@Mixin(net.minecraft.client.multiplayer.ClientPacketListener.class)
public abstract class HostLossMixin {

    //? if >=1.20.5 {
    @Inject(method = "onDisconnect", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/telemetry/WorldSessionTelemetryManager;onDisconnect()V"), cancellable = true)
    private void permalan$stay(net.minecraft.network.DisconnectionDetails details, CallbackInfo ci) {
        boolean playing = (Object) this instanceof net.minecraft.client.multiplayer.ClientPacketListener;
        if (playing && HostLoss.stays(details.reason())) ci.cancel();
    }
    //?} else {
    /*@Inject(method = "onDisconnect", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;clearLevel()V"), cancellable = true)
    private void permalan$stay(net.minecraft.network.chat.Component reason, CallbackInfo ci) {
        if (HostLoss.stays(reason)) ci.cancel();
    }
    *///?}

    /**
     * When a connection breaks, Minecraft first describes the whole computer in a report, on the thread the connection
     * is on. That can take many seconds, nobody hears of the loss before it is done, and whoever wants to hang up waits
     * for it: the next host's game stands still. There is nothing to report when the other computer is just gone.
     */
    //? if >=1.21 {
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "createDisconnectionInfo", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientCommonPacketListenerImpl;storeDisconnectionReport(Lnet/minecraft/network/protocol/Packet;Ljava/lang/Throwable;)Ljava/util/Optional;"))
    private java.util.Optional<java.nio.file.Path> permalan$noReport(net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl self,
            net.minecraft.network.protocol.Packet<?> packet, Throwable error,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<java.util.Optional<java.nio.file.Path>> store) {
        if (error instanceof java.io.IOException && dev.permalan.client.ActiveJoin.current() != null) return java.util.Optional.empty();
        return store.call(self, packet, error);
    }
    //?}
}
