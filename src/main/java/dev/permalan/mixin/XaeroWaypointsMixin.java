// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.XaeroMaps;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A permanent world has the same waypoints as a guest and as host: see {@link XaeroMaps}. */
@Pseudo
@Mixin(targets = "xaero.hud.minimap.world.state.MinimapWorldStateUpdater", remap = false)
public abstract class XaeroWaypointsMixin {
    @Inject(method = "getAutoRootContainerPath*", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$sameWaypoints(CallbackInfoReturnable<Object> cir) {
        Object root = XaeroMaps.rootPath(cir.getReturnValue());
        if (root != cir.getReturnValue()) cir.setReturnValue(root);
    }

    @Inject(method = "getPotentialWorldNode*", at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$sameWorld(CallbackInfoReturnable<String> cir) {
        String node = XaeroMaps.node(cir.getReturnValue());
        if (node != null && !node.equals(cir.getReturnValue())) cir.setReturnValue(node);
    }
}
