// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.LodFolders;
import java.nio.file.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Voxy cannot be told where to keep its terrain: see {@link LodFolders}. */
@Pseudo
@Mixin(targets = "me.cortex.voxy.client.VoxyClientInstance", remap = false)
public abstract class SameVoxyMixin {
    @Inject(method = "getBasePath*", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private static void permalan$sameWorld(CallbackInfoReturnable<Path> cir) {
        Path same = LodFolders.voxy(cir.getReturnValue());
        if (same != null) cir.setReturnValue(same);
    }
}
