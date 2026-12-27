// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.access.LocalAccess;
import dev.permalan.client.PermaLanClient;
import dev.permalan.client.ui.MenuButtons;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PauseScreen.class)
//? if >=1.15 {
public abstract class PauseScreenMixin extends Screen {
    protected PauseScreenMixin(Component title) {
        super(title);
    }
//?} else {
/*// Forge 1.14 loads whatever a mixin extends, too early for the mixins of Screen: this one does not extend it.
public abstract class PauseScreenMixin {
*///?}

    //? if >=1.14 {
    @Shadow
    @Final
    private boolean showPauseMenu;
    //?}

    @Inject(method = "init()V", at = @At("TAIL"))
    private void permalan$onInit(CallbackInfo ci) {
        //? if >=1.14 {
        if (!showPauseMenu) {
            return;
        }
        //?}
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if ((server != null && !PermaLanClient.isPermanentWorld(server)) || !LocalAccess.mayUseMenu()) {
            return;
        }
        this.addRenderableWidget(MenuButtons.status((Screen) (Object) this));
    }
}
