// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link KeptSyncedConfigsMixin}: newer versions of the same. NeoForge itself: see {@link Seamless}. */
@Pseudo
//? if fabric {
@Mixin(targets = "net.neoforged.fml.config.ConfigTracker", remap = false)
//?} else
//@Mixin(targets = "fuzs.forgeconfigapiport.fabric.OnlyThere", remap = false)
public abstract class KeptConfigsMixin {
    @Inject(method = "unloadConfigs", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$keep(CallbackInfo ci) {
        if (Seamless.isOn()) ci.cancel();
    }
}
