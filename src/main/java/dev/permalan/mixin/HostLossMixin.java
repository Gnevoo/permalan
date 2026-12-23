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
}
