// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Curtain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Roughly Enough Items makes its lists on one thread of its own. When a second set of recipes arrives the game waits
 * until it has given up the first ones. It does so by itself, and the new ones are next in line, so on the way to the
 * next host nobody waits.
 */
@Pseudo
@Mixin(targets = "me.shedaniel.rei.impl.common.plugins.ReloadManagerImpl", remap = false)
public abstract class ReiReloadMixin {
    @Inject(
        method = "terminateReloadTasks",
        at = @At(value = "INVOKE", target = "Ljava/lang/System;currentTimeMillis()J", ordinal = 0),
        cancellable = true, require = 0, remap = false
    )
    private static void permalan$goOn(CallbackInfo ci) {
        if (Curtain.isUp()) ci.cancel();
    }
}
