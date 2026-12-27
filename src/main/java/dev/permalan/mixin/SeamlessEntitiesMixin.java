// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.handoff.HostLoss;
import dev.permalan.handoff.Seamless;
import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link Seamless}: a creature that cannot do without its server stands still in the old world, and the game goes on. */
@Mixin(Level.class)
public abstract class SeamlessEntitiesMixin {
    @Inject(method = "guardEntityTick", at = @At("HEAD"), cancellable = true)
    private <T extends Entity> void permalan$oldWorld(Consumer<T> tick, T entity, CallbackInfo ci) {
        if (!Seamless.isOn() && !HostLoss.isCutOff()) return;
        if (!((Object) this instanceof ClientLevel)) return;
        ci.cancel();
        Seamless.tickOld(tick, entity);
    }
}
