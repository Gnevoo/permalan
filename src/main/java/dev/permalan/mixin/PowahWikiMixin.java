// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Curtain;
import java.util.Map;
import java.util.function.BiConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Whenever recipes arrive, Powah looks through all of them for each of its items, twice, for its guide: two seconds in
 * Prominence II. With the next host it is the same world, and the guide stays as it is.
 */
@Pseudo
@Mixin(targets = "owmii.powah.lib.client.wiki.Wiki", remap = false)
public abstract class PowahWikiMixin {
    @Unique
    private static boolean permalan$written;

    @WrapOperation(method = "*", at = @At(value = "INVOKE", target = "Ljava/util/Map;forEach(Ljava/util/function/BiConsumer;)V", remap = false), require = 0, remap = false)
    private static void permalan$keep(Map<?, ?> wikis, BiConsumer<?, ?> write, Operation<Void> forEach) {
        if (permalan$written && Curtain.isUp()) return;
        forEach.call(wikis, write);
        permalan$written = true;
    }
}
