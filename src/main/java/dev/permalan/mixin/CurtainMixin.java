// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Curtain;
import net.minecraft.client.gui.screens.Overlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=26.2 {
/*import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Redirect;
*///?}

/**
 * The picture of {@link Curtain} is drawn, and keeps the mouse from the screens below, like the game's own overlays.
 * It is not one of them: the game does not open a world while it has one.
 */
//? if >=26.2 {
/*@Mixin(net.minecraft.client.gui.Gui.class)
*///?} else
@Mixin(net.minecraft.client.Minecraft.class)
public abstract class CurtainMixin {
    //? if >=26.2 {
    /*@Shadow
    private Overlay overlay;

    @Inject(method = "overlay", at = @At("RETURN"), cancellable = true)
    private void permalan$cover(CallbackInfoReturnable<Overlay> cir) {
        if (cir.getReturnValue() == null) cir.setReturnValue(Curtain.coverUnlessOpening());
    }

    @Redirect(method = "extractRenderState", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lnet/minecraft/client/gui/Gui;overlay:Lnet/minecraft/client/gui/screens/Overlay;"))
    private Overlay permalan$draw(net.minecraft.client.gui.Gui self) {
        return overlay != null ? overlay : Curtain.cover();
    }
    *///?} else {
    @Inject(method = "getOverlay", at = @At("RETURN"), cancellable = true)
    private void permalan$cover(CallbackInfoReturnable<Overlay> cir) {
        if (cir.getReturnValue() == null) cir.setReturnValue(Curtain.cover());
    }
    //?}
}
