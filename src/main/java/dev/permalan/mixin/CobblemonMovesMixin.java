// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.CobblemonAhead;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See {@link CobblemonAhead#keepsForNow}. The third map it clears is only for the script engine. */
@Pseudo
@Mixin(targets = "com.cobblemon.mod.common.api.moves.Moves", remap = false)
public abstract class CobblemonMovesMixin {
    @Redirect(method = "reload", at = @At(value = "INVOKE", target = "Ljava/util/Map;clear()V", ordinal = 0), require = 0, remap = false)
    private void permalan$keep(Map<?, ?> moves) {
        if (!CobblemonAhead.keepsForNow(moves)) moves.clear();
    }

    @Redirect(method = "reload", at = @At(value = "INVOKE", target = "Ljava/util/Map;clear()V", ordinal = 1), require = 0, remap = false)
    private void permalan$keepNumbers(Map<?, ?> moves) {
        if (!CobblemonAhead.keepsForNow(moves)) moves.clear();
    }

    @Inject(
        method = "reload",
        at = @At(value = "INVOKE", target = "Lcom/cobblemon/mod/common/battles/runner/ShowdownService;getRegistryData(Ljava/lang/String;)Lcom/google/gson/JsonArray;", shift = At.Shift.AFTER),
        require = 0, remap = false
    )
    private void permalan$replace(CallbackInfo ci) {
        CobblemonAhead.replaceNow();
    }
}
