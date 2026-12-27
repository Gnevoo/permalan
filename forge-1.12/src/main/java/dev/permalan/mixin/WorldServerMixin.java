// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.GameCompatKt;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldServer.class)
public abstract class WorldServerMixin {
    /**
     * The end of the last save: vanilla waits for its writing thread here. That thread can leave its queue in the
     * very moment another chunk arrives, which then stays in memory; the final upload needs every one on the disk.
     */
    @Inject(method = "flush", at = @At("HEAD"))
    private void permalan$writeLeftovers(CallbackInfo ci) {
        GameCompatKt.queueLeftoverChunks((WorldServer) (Object) this);
    }
}
