// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Forge Config API Port forgets the settings of a server when its connection ends. While the way to the next host is
 * being opened the old world is still there, and a mod that asks for one of them would bring the game down. The next
 * host sends its own.
 */
@Pseudo
@Mixin(targets = "fuzs.forgeconfigapiport.impl.network.config.ConfigSync", remap = false)
public abstract class KeptSyncedConfigsMixin {
    @Inject(method = "unloadSyncedConfig", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void permalan$keep(CallbackInfo ci) {
        if (Seamless.isOn()) ci.cancel();
    }
}
