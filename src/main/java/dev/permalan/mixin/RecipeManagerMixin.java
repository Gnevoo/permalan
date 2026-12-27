// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.PreparedRecipes;
import net.minecraft.world.item.crafting.RecipeManager;
import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21.2 {
/*import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.crafting.RecipeMap;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/** A new server prepares its recipes for the recipe book; for a world loaded ahead that is done ahead as well. */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin implements PreparedRecipes {
    //? if >=1.21.2 {
    /*@Shadow
    private RecipeMap recipes;

    @Unique
    private FeatureFlagSet permalan$ready;

    /^* Some mods put their own recipes in later, all at once. ^/
    @Unique
    private RecipeMap permalan$readyRecipes;

    @Override
    public void permalan$prepare(FeatureFlagSet flags) {
        permalan$ready = null;
        ((RecipeManager) (Object) this).finalizeRecipeLoading(flags);
        permalan$ready = flags;
        permalan$readyRecipes = recipes;
    }

    @Inject(method = "finalizeRecipeLoading", at = @At("HEAD"), cancellable = true)
    private void permalan$prepared(FeatureFlagSet flags, CallbackInfo ci) {
        boolean ready = flags.equals(permalan$ready) && permalan$readyRecipes == recipes;
        permalan$ready = null;
        permalan$readyRecipes = null;
        if (ready) ci.cancel();
    }
    *///?}
}
