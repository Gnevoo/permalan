// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.ShadowServer;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No creatures in a shadow world: they come from the host, and mods that act on each new one expect a server that has
 * been started.
 */
@Mixin(ServerLevel.class)
public abstract class ShadowServerLevelMixin {
    @Inject(method = {"addWorldGenChunkEntities", "addLegacyChunkEntities"}, at = @At("HEAD"), cancellable = true)
    private void permalan$noEntities(Stream<Entity> entities, CallbackInfo ci) {
        if (ShadowServer.isShadow(((ServerLevel) (Object) this).getServer())) ci.cancel();
    }
}
