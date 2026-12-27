// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drops vanilla's "Local game hosted on port N" line when PermaLAN takes over the world that was
 * just opened to LAN (B50): players join with the PermaLAN invite, so the port only confuses.
 * require = 0: if a version routes that line elsewhere, it simply stays.
 */
@Mixin(ChatComponent.class)
public abstract class ChatPublishLineMixin {
    // The menu's line comes from the client, the one of /publish from the server
    //? if >=26.1 {
    /*@Inject(method = {"addClientSystemMessage(Lnet/minecraft/network/chat/Component;)V", "addServerSystemMessage(Lnet/minecraft/network/chat/Component;)V"}, at = @At("HEAD"), cancellable = true, require = 0)
    *///?} else
    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void permalan$dropPublishLine(Component message, CallbackInfo ci) {
        if (PermaLanClient.shouldDropPublishLine(message)) ci.cancel();
    }
}
