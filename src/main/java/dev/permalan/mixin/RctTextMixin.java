// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.google.gson.JsonElement;
import dev.permalan.compat.NotAString;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Radical Cobblemon Trainers reads the text of its 1,700 trainers when a world opens, and finds out that a text is
 * not a plain string by the exception it gets. Writing down where that happened took most of the seconds the new
 * host needed; nobody reads it, so the same exception goes without it.
 */
@Pseudo
@Mixin(targets = "com.gitlab.srcmc.rctapi.api.util.Text$Deserializer", remap = false)
public abstract class RctTextMixin {
    @Redirect(
        method = "deserialize(Lcom/google/gson/JsonElement;Ljava/lang/reflect/Type;Lcom/google/gson/JsonDeserializationContext;)Lcom/gitlab/srcmc/rctapi/api/util/Text;",
        at = @At(value = "INVOKE", target = "Lcom/google/gson/JsonElement;getAsString()Ljava/lang/String;"),
        require = 0, remap = false
    )
    private String permalan$string(JsonElement json) {
        if (json.isJsonObject()) throw NotAString.INSTANCE;
        return json.getAsString();
    }
}
