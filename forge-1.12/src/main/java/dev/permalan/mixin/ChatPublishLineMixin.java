// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.util.text.ITextComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Drops "Local game hosted on port N" when PermaLAN takes over the world (B50): players join with the invite. */
@Mixin(GuiNewChat.class)
public abstract class ChatPublishLineMixin {
    @Inject(method = "printChatMessage", at = @At("HEAD"), cancellable = true, require = 0)
    private void permalan$dropPublishLine(ITextComponent message, CallbackInfo ci) {
        if (PermaLanClient.shouldDropPublishLine(message)) ci.cancel();
    }
}
