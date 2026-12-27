// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.Curtain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client Sort fills all the creative tabs again, to know the order of the items, whenever the server says what the player
 * may do. The next host has the same items in the same order.
 */
@Pseudo
@Mixin(targets = "dev.terminalmc.clientsort.client.order.CreativeSearchOrder", remap = false)
public abstract class ClientSortMixin {
    @Inject(method = "tryRefreshStackPositionMap", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void permalan$sameOrder(CallbackInfo ci) {
        if (Curtain.isUp()) ci.cancel();
    }
}
