// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Curtain;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What was said is still there with the next host. */
@Mixin(ChatComponent.class)
public abstract class ChatComponentMixin {
    @Inject(method = "clearMessages", at = @At("HEAD"), cancellable = true)
    private void permalan$keep(boolean sentToo, CallbackInfo ci) {
        if (Curtain.INSTANCE.isUp()) ci.cancel();
    }
}
