// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.LiveSaves;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A creature that goes from one chunk to the next: the next host must get both at once. See {@link LiveSaves}. */
@Mixin(targets = "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback")
public abstract class CrossedColumnMixin {

    @Shadow @Final private EntityAccess entity;
    @Shadow private long currentSectionKey;

    @Inject(method = "onMove", at = @At("HEAD"))
    private void permalan$crossed(CallbackInfo ci) {
        if (!LiveSaves.getWatching() || !((Object) entity instanceof Entity moved)) return;
        int x = SectionPos.x(currentSectionKey), z = SectionPos.z(currentSectionKey);
        int toX = moved.blockPosition().getX() >> 4, toZ = moved.blockPosition().getZ() >> 4;
        if ((x != toX || z != toZ) && moved.level() instanceof ServerLevel level) LiveSaves.crossed(level, x, z, toX, toZ);
    }
}
