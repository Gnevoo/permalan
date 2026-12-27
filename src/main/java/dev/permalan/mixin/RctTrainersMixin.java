// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.RctAhead;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link RctAhead}. */
@Pseudo
@Mixin(targets = "com.gitlab.srcmc.rctmod.api.service.TrainerManager", remap = false)
public abstract class RctTrainersMixin {
    @Inject(method = "forceReload", at = @At("HEAD"), require = 0, remap = false)
    private void permalan$begin(ResourceManager resources, CallbackInfo ci) {
        RctAhead.begin(resources);
    }

    @Inject(method = "forceReload", at = @At("RETURN"), require = 0, remap = false)
    private void permalan$end(ResourceManager resources, CallbackInfo ci) {
        RctAhead.end();
    }
}
