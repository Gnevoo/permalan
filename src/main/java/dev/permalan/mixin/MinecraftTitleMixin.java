// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.HandoffTitle;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftTitleMixin {

    @Inject(method = "createTitle", at = @At("RETURN"), cancellable = true)
    private void permalan$appendHandoffTitle(CallbackInfoReturnable<String> cir) {
        String suffix = HandoffTitle.suffix();
        if (suffix != null && !suffix.isEmpty()) {
            cir.setReturnValue(cir.getReturnValue() + " - " + suffix);
        }
    }
}
