// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import org.spongepowered.asm.mixin.Mixin;
import dev.permalan.compat.HostIds;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link HostIds}. Fabric's own mixin puts the method in the registries, so this one has to come after it. */
//? if neoforge {
/*@Mixin(value = net.neoforged.neoforge.registries.RegistryManager.class, remap = false)
*///?} else if forge {
/*@Mixin(value = net.minecraftforge.registries.GameData.class, remap = false)
*///?} else
@Mixin(value = net.minecraft.core.MappedRegistry.class, priority = 1500)
public abstract class SeamlessRegistriesMixin {
    //? if fabric {
    @Inject(method = "unmap", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void permalan$inUse(CallbackInfo ci) {
        if (HostIds.stay()) ci.cancel();
    }
    //?}
    //? if !fabric {
    /*@Inject(method = "revertToFrozen", at = @At("HEAD"), cancellable = true)
    private static void permalan$inUse(CallbackInfo ci) {
        if (HostIds.stay()) ci.cancel();
    }
    *///?}
}
