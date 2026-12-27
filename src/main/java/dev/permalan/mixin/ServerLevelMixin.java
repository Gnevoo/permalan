// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    //? if <1.14 {
    /*/^*
     * The end of the last save: vanilla waits for its writing thread here. That thread can leave its queue in the
     * very moment another chunk arrives, which then stays in memory; the final upload needs every one on the disk.
     ^/
    @Inject(method = "close()V", at = @At("HEAD"))
    private void permalan$writeLeftovers(CallbackInfo ci) {
        dev.permalan.compat.GameCompatKt.queueLeftoverChunks((ServerLevel) (Object) this);
    }
    *///?}
}
