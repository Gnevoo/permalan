// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.access.LocalAccess;
import dev.permalan.client.PermaLanClient;
import net.minecraft.client.Minecraft;
//? if >=1.19.4 {
import net.minecraft.client.gui.components.Button;
//?} else
/*import dev.hopline.compat.legacy.Button;*/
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
public abstract class PauseScreenMixin extends Screen {

    @Shadow
    @Final
    private boolean showPauseMenu;

    protected PauseScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void permalan$onInit(CallbackInfo ci) {
        if (!showPauseMenu) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if ((server != null && !PermaLanClient.isPermanentWorld(server)) || !LocalAccess.mayUseMenu()) {
            return;
        }
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.status.button"), btn ->
                PermaLanClient.openMenu(this)
            ).bounds(5, 5, 80, 20).build()
        );
    }
}
