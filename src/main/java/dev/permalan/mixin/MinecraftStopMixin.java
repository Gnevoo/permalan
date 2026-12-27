// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftStopMixin {

    @Inject(method = "stop()V", at = @At("HEAD"), cancellable = true)
    private void permalan$onStop(CallbackInfo ci) {
        if (PermaLanClient.shouldDeferStop((Minecraft) (Object) this)) {
            ci.cancel();
        }
    }
}
