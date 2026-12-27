// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.KeptJei;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** JEI stays as it is while the world changes hands: see {@link KeptJei}. */
@Pseudo
@Mixin(targets = "mezz.jei.library.startup.JeiStarter", remap = false)
public abstract class JeiStarterMixin {
    @Inject(method = "stop()V", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$stop(CallbackInfo ci) {
        if (KeptJei.INSTANCE.keep(this)) ci.cancel();
    }

    @Inject(method = "start()V", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$start(CallbackInfo ci) {
        if (KeptJei.INSTANCE.reuse()) ci.cancel();
    }

    @Inject(method = "start()V", at = @At("TAIL"), require = 0, remap = false)
    private void permalan$started(CallbackInfo ci) {
        KeptJei.INSTANCE.started();
    }
}
