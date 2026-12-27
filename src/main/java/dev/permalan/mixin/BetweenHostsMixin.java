// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Between;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link Between}: nothing done to a world that is on its way to the next host would last. */
@Mixin(Minecraft.class)
public abstract class BetweenHostsMixin {

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void permalan$attack(CallbackInfoReturnable<Boolean> cir) {
        if (Between.isOn()) cir.setReturnValue(false);
    }

    @Inject(method = {"continueAttack", "startUseItem"}, at = @At("HEAD"), cancellable = true)
    private void permalan$use(CallbackInfo ci) {
        if (Between.isOn()) ci.cancel();
    }
}
