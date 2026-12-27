// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ActiveJoin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.multiplayer.WorldClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaving through the menu is no lost connection. */
@Mixin(WorldClient.class)
public abstract class PauseScreenDisconnectMixin {
    @Inject(method = "sendQuittingDisconnectingPacket", at = @At("HEAD"))
    private void permalan$onDisconnect(CallbackInfo ci) {
        if (Minecraft.getMinecraft().currentScreen instanceof GuiIngameMenu) ActiveJoin.clear();
    }
}
