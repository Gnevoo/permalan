// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

//? if fabric || neoforge {
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
//?}
import dev.permalan.client.ServerListBridge;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Permanent worlds are joined from the server list, never opened from Singleplayer. Vanilla's list is
 * filtered in {@link WorldSelectionListMixin}; menu mods that build their own world list (Dreams Menu,
 * etc.) read the summaries straight from here, so filter them at the source too.
 */
//? if >=1.14 {
@Mixin(LevelStorageSource.class)
//?} else
/*@Mixin(net.minecraft.world.level.storage.McRegionUpgrader.class) // the other one is an interface here*/
public abstract class LevelStorageSourceMixin {
    //? if <1.19 {
    /*@Inject(method = "getLevelList", at = @At("RETURN"), cancellable = true)
    private void permalan$dropPermanent(CallbackInfoReturnable<List<LevelSummary>> cir) {
        List<LevelSummary> kept = new ArrayList<>(cir.getReturnValue());
        kept.removeIf(summary -> ServerListBridge.isPermanentWorld(summary.getLevelId()));
        cir.setReturnValue(kept);
    }
    *///?} else if forge {
    /*// Forge 1.20.1 does not bundle MixinExtras: modify the return value with core Mixin.
    @Inject(method = "loadLevelSummaries", at = @At("RETURN"), cancellable = true)
    private void permalan$dropPermanent(CallbackInfoReturnable<CompletableFuture<List<LevelSummary>>> cir) {
        cir.setReturnValue(cir.getReturnValue().thenApply(levels -> {
            List<LevelSummary> kept = new ArrayList<>(levels.size());
            for (LevelSummary summary : levels) {
                if (!ServerListBridge.isPermanentWorld(summary.getLevelId())) kept.add(summary);
            }
            return kept;
        }));
    }
    *///?} else {
    @ModifyReturnValue(method = "loadLevelSummaries", at = @At("RETURN"))
    private CompletableFuture<List<LevelSummary>> permalan$dropPermanent(CompletableFuture<List<LevelSummary>> original) {
        return original.thenApply(levels -> {
            List<LevelSummary> kept = new ArrayList<>(levels.size());
            for (LevelSummary summary : levels) {
                if (!ServerListBridge.isPermanentWorld(summary.getLevelId())) kept.add(summary);
            }
            return kept;
        });
    }
    //?}
}
