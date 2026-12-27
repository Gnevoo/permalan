// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.QuietExit;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The host that left waits in the world until the next one has it: nothing may happen to it meanwhile. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerLeavingMixin {

    @Inject(method = "isInvulnerableTo", at = @At("HEAD"), cancellable = true)
    private void permalan$leaving(CallbackInfoReturnable<Boolean> cir) {
        if (QuietExit.protects(((ServerPlayer) (Object) this).getUUID())) cir.setReturnValue(true);
    }
}
