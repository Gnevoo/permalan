// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Seamless;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every error in the world becomes a report about the whole computer, which takes the game up to several seconds. Between
 * two hosts it goes on after such an error (see {@link Seamless#live}), so there it does not look at the hardware.
 */
@Mixin(net.minecraft.SystemReport.class)
public abstract class SystemReportMixin {
    @Inject(method = "putHardware", at = @At("HEAD"), cancellable = true)
    private void permalan$notNow(CallbackInfo ci) {
        if (Seamless.isOn()) ci.cancel();
    }
}
