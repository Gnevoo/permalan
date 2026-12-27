// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.ServerListBridge;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.world.level.storage.LevelSummary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Permanent (PermaLAN) worlds leave the Singleplayer list: they are joined from the server list. */
@Mixin(WorldSelectionList.class)
public abstract class WorldSelectionListMixin {
    // Before 1.19 the list reads its worlds straight from LevelStorageSource (LevelStorageSourceMixin).
    //? if >=1.19 {
    /**
     * Drop permanent worlds from the levels before the list is filled. Mods that rebuild the list
     * themselves from this argument (Cherished Worlds puts favourites first with its own filter,
     * skipping {@code filterAccepts}) then never see them either.
     */
    @ModifyVariable(method = "fillLevels(Ljava/lang/String;Ljava/util/List;)V", at = @At("HEAD"), argsOnly = true)
    private List<LevelSummary> permalan$dropPermanent(List<LevelSummary> levels) {
        if (levels == null) return null;
        List<LevelSummary> kept = new ArrayList<>(levels.size());
        for (LevelSummary summary : levels) {
            if (!ServerListBridge.isPermanentWorld(summary.getLevelId())) kept.add(summary);
        }
        return kept.size() == levels.size() ? levels : kept;
    }

    @Inject(method = "filterAccepts", at = @At("HEAD"), cancellable = true)
    private void permalan$hidePermanent(String filter, LevelSummary summary, CallbackInfoReturnable<Boolean> cir) {
        if (ServerListBridge.isPermanentWorld(summary.getLevelId())) {
            cir.setReturnValue(false);
        }
    }
    //?}
}
