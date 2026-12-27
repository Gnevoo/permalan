// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.LiveSaves;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Chests, furnaces, machines: here they say that they have something new to save. See {@link LiveSaves}. */
@Mixin(Level.class)
public abstract class ChangedBlockEntityMixin {

    @Inject(method = "blockEntityChanged", at = @At("HEAD"))
    private void permalan$changed(BlockPos pos, CallbackInfo ci) {
        if ((Object) this instanceof ServerLevel level) LiveSaves.changed(level, pos);
    }
}
