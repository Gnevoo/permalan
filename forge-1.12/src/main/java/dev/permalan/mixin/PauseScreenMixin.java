// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.hopline.compat.legacy.Texts;
import dev.permalan.access.LocalAccess;
import dev.permalan.client.PermaLanClient;
import dev.permalan.mc.gui.Button;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.server.integrated.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiIngameMenu.class)
public abstract class PauseScreenMixin extends GuiScreen {
    @Inject(method = "initGui", at = @At("TAIL"))
    private void permalan$onInit(CallbackInfo ci) {
        IntegratedServer server = mc.getIntegratedServer();
        if ((server != null && !PermaLanClient.isPermanentWorld(server)) || !LocalAccess.mayUseMenu()) return;
        addButton(Button.builder(Texts.translatable("permalan.status.button"), btn -> PermaLanClient.openMenu(this))
            .bounds(5, 5, 80, 20).build());
    }
}
