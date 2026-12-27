// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ActiveJoin;
import net.minecraft.client.gui.screens.PauseScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=1.21.9 {
/*@Mixin(net.minecraft.client.Minecraft.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "disconnectFromWorld", at = @At("HEAD"))
*///?} else if >=1.21.6 {
/*@Mixin(PauseScreen.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "disconnectFromWorld", at = @At("HEAD"))
*///?} else if <1.19.4 {
/*// The button's code has no name of its own here: it is told by the level it leaves.
@Mixin(net.minecraft.client.multiplayer./^? if >=1.15 {^/ClientLevel/^?} else {^//^MultiPlayerLevel^//^?}^/.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "disconnect()V", at = @At("HEAD"))
*///?} else {
@Mixin(PauseScreen.class)
public abstract class PauseScreenDisconnectMixin {

    @Inject(method = "onDisconnect()V", at = @At("HEAD"))
//?}
    private /*? if >=1.21.6 && <1.21.9 {*//*static *//*?}*/void permalan$onDisconnect(CallbackInfo ci) {
        //? if <1.19.4
        /*if (!(net.minecraft.client.Minecraft.getInstance().screen instanceof PauseScreen)) return;*/
        ActiveJoin.clear();
    }
}
