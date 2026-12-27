// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ui.CloudIndicator;
//? if >=1.21
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
//? if >=1.20 {
import net.minecraft.client.gui.GuiGraphics;
//?} else
/*import dev.hopline.compat.legacy.GuiGraphics;*/
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=26.2 {
/*@Mixin(net.minecraft.client.gui.Hud.class) // the HUD moved out of Gui in 26.2
*///?} else
@Mixin(Gui.class)
public abstract class GuiMixin {

    //? if >=26.4 {
    /*@Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;)V", at = @At("TAIL"))
    private void permalan$onRender(GuiGraphics guiGraphics, CallbackInfo ci) {
    *///?} else {
    @Inject(
        //? if >=26.1 {
        /*method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
        *///?} else if >=1.21 {
        method = "render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V",
        //?} else if >=1.20 {
        /*method = "render(Lnet/minecraft/client/gui/GuiGraphics;F)V",
        *///?} else if >=1.16 {
        /*method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;F)V",
        *///?} else
        /*method = "render(F)V",*/
        at = @At("TAIL")
    )
    //? if >=1.21 {
    private void permalan$onRender(GuiGraphics guiGraphics, DeltaTracker deltaTracker, CallbackInfo ci) {
    //?} else if >=1.20 {
    /*private void permalan$onRender(GuiGraphics guiGraphics, float partialTick, CallbackInfo ci) {
    *///?} else if >=1.16 {
    /*private void permalan$onRender(com.mojang.blaze3d.vertex.PoseStack poseStack, float partialTick, CallbackInfo ci) {
        GuiGraphics guiGraphics = new GuiGraphics(poseStack);
    *///?} else {
    /*private void permalan$onRender(float partialTick, CallbackInfo ci) {
        GuiGraphics guiGraphics = new GuiGraphics();
    *///?}
    //?}
        CloudIndicator.draw(guiGraphics);
    }
}
