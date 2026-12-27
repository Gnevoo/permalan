// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
//? if >=1.19
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Worlds bound to a PermaLAN cloud go through the join flow even when opened from the singleplayer list. */
//? if >=1.19 {
@Mixin(WorldOpenFlows.class)
//?} else
/*@Mixin(net.minecraft.client.Minecraft.class)*/
public abstract class WorldOpenFlowsMixin {

    //? if >=1.20.5 {
    @Inject(method = "openWorld(Ljava/lang/String;Ljava/lang/Runnable;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String levelId, Runnable onFail, CallbackInfo ci) {
    //?} else if >=1.20.2 {
    /*@Inject(method = "checkForBackupAndLoad(Ljava/lang/String;Ljava/lang/Runnable;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String levelId, Runnable onFail, CallbackInfo ci) {
    *///?} else if >=1.19 {
    /*@Inject(method = "loadLevel(Lnet/minecraft/client/gui/screens/Screen;Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(net.minecraft.client.gui.screens.Screen lastScreen, String levelId, CallbackInfo ci) {
    *///?} else if <1.16 {
    /*@Inject(method = "selectLevel(Ljava/lang/String;Ljava/lang/String;Lnet/minecraft/world/level/LevelSettings;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String levelId, String name, net.minecraft.world.level.LevelSettings created, CallbackInfo ci) {
        if (created != null) return; // a new world
    *///?} else {
    /*@Inject(method = "loadLevel(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String levelId, CallbackInfo ci) {
    *///?}
        if (PermaLanClient.interceptOpenWorld(levelId)) {
            ci.cancel();
        }
    }
}
