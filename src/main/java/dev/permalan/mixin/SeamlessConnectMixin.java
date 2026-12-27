// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.gui.screens.ConnectScreen;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Seamless;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.injection.At;

/** See {@link dev.permalan.handoff.Seamless}: connecting to another host while the player is still in the old world. */
@Mixin(ConnectScreen.class)
public abstract class SeamlessConnectMixin {
    //? if >=1.21.9 {
    /*@WrapOperation(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;disconnectWithProgressScreen(Z)V"))
    private static void permalan$stay(Minecraft mc, boolean stopSound, Operation<Void> leave) {
        if (!Seamless.isOn()) leave.call(mc, stopSound);
    }
    *///?} else {
    //? if >=1.20.5 {
    @WrapOperation(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;disconnect()V"))
    //?} else
    /*@WrapOperation(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;clearLevel()V"))*/
    private static void permalan$stay(Minecraft mc, Operation<Void> leave) {
        if (!Seamless.isOn()) leave.call(mc);
    }
    //?}

    //? if >=26.2 {
    /*@WrapOperation(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"))
    private static void permalan$noScreen(net.minecraft.client.gui.Gui self, Screen screen, Operation<Void> show) {
    *///?} else {
    @WrapOperation(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"))
    private static void permalan$noScreen(Minecraft self, Screen screen, Operation<Void> show) {
    //?}
        if (Seamless.isOn()) Seamless.connecting(screen);
        else show.call(self, screen);
    }
}
