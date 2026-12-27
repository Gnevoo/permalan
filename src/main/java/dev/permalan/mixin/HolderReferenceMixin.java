// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.compat.OldRegistries;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets what is kept from the last connection go on with the registries of the new one: see {@link OldRegistries}. */
@Mixin(Holder.Reference.class)
public abstract class HolderReferenceMixin<T> implements OldRegistries.Reference {
    @Shadow
    @Final
    @Mutable
    private HolderOwner<T> owner;

    @Shadow
    private T value;

    //? if >=26.4 {
    /*@Shadow
    private it.unimi.dsi.fastutil.objects.ReferenceSet<TagKey<T>> tags;
    *///?} else {
    @Shadow
    private Set<TagKey<T>> tags;
    //?}

    //? if >=26.1 {
    /*@Shadow
    private net.minecraft.core.component.DataComponentMap components;
    *///?}

    @Override
    public Object permalan$owner() {
        return owner;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void permalan$become(Object other) {
        HolderReferenceMixin<T> o = (HolderReferenceMixin<T>) other;
        owner = o.owner;
        value = o.value;
        tags = o.tags;
        //? if >=26.1
        //components = o.components;
    }

    @Inject(method = "canSerializeIn", at = @At("RETURN"), cancellable = true)
    private void permalan$canSerializeIn(HolderOwner<T> context, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && OldRegistries.INSTANCE.same(owner, context)) cir.setReturnValue(true);
    }
}
