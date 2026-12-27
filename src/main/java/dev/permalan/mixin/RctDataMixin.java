// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.RctAhead;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link RctAhead}. */
@Pseudo
@Mixin(targets = "com.gitlab.srcmc.rctmod.api.data.pack.DataPackManager", remap = false)
public abstract class RctDataMixin {
    @Inject(
        method = "loadResource(Ljava/lang/String;Ljava/lang/String;Ljava/util/function/Consumer;Ljava/lang/Class;)V",
        at = @At("HEAD"), cancellable = true, require = 0, remap = false
    )
    private void permalan$ready(String trainer, String context, Consumer<Object> use, Class<?> type, CallbackInfo ci) {
        Object ready = RctAhead.take(trainer, context);
        if (ready == null || !type.isInstance(ready)) return;
        use.accept(ready);
        ci.cancel();
    }
}
