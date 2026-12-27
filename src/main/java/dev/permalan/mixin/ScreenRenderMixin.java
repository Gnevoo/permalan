// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.SlowSaveHint;
//? if >=1.20 {
import net.minecraft.client.gui.GuiGraphics;
//?} else
/*import dev.hopline.compat.legacy.GuiGraphics;*/
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws PermaLAN's slow-save hint on vanilla's "Saving world" screen (see SlowSaveHint). While the
 * client waits for the integrated server to stop it neither ticks nor draws the HUD (GuiMixin); it
 * only renders the current screen, so this is the one place the hint can appear. The vanilla saving
 * screens (GenericDirtMessageScreen on 1.20.1, GenericMessageScreen later) call Screen.render via
 * super or inherit it. Outside a slow shutdown the hook costs one volatile read per frame.
 */
//? if >=1.20 {
@Mixin(Screen.class)
//?} else
/*@Mixin(net.minecraft.client.renderer.GameRenderer.class)*/
public abstract class ScreenRenderMixin {

    //? if >=26.4 {
    /*@Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;)V", at = @At("TAIL"))
    private void permalan$onRender(GuiGraphics guiGraphics, CallbackInfo ci) {
    *///?} else if >=26.1 {
    /*@Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("TAIL"))
    private void permalan$onRender(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
    *///?} else if >=1.20 {
    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("TAIL"))
    private void permalan$onRender(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
    //?}
    //? if >=1.20
        SlowSaveHint.draw((Screen) (Object) this, guiGraphics);

    //? if <1.20 {
    /*// Hover texts and hints of older versions are drawn here too, over everything the screen has drawn.
    @Inject(method = "render(FJZ)V", at = @At("TAIL"))
    private void permalan$onRender(float partialTick, long nanos, boolean renderLevel, CallbackInfo ci) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        Screen screen = mc.screen;
        if (screen == null || mc.noRender/^? if >=1.14 {^/ || mc.getOverlay() != null/^?}^/) return;
        GuiGraphics guiGraphics = new GuiGraphics(/^? if >=1.16 {^/new com.mojang.blaze3d.vertex.PoseStack()/^?}^/);
        SlowSaveHint.draw(screen, guiGraphics);
        dev.permalan.compat.legacy.HoverTexts.draw(screen, guiGraphics);
    *///?}
    }
}
