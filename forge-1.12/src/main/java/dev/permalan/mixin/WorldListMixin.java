// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import net.minecraft.world.chunk.storage.AnvilSaveConverter;
import net.minecraft.world.storage.WorldSummary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/** Permanent worlds are joined from the server list, never opened from Singleplayer. */
@Mixin(AnvilSaveConverter.class)
public abstract class WorldListMixin {
    @Inject(method = "getSaveList", at = @At("RETURN"), cancellable = true)
    private void permalan$dropPermanent(CallbackInfoReturnable<List<WorldSummary>> cir) {
        List<WorldSummary> kept = new ArrayList<>(cir.getReturnValue());
        kept.removeIf(summary -> ServerListBridge.isPermanentWorld(summary.getFileName()));
        cir.setReturnValue(kept);
    }
}
