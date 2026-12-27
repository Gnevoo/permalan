// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Seamless;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Between two hosts the game goes on in a world whose connection is gone, which no mod has been made for. What one of
 * them cannot do there is left out: see {@link Seamless#live} and {@link Seamless#draw}.
 */
@Mixin(Minecraft.class)
public abstract class SeamlessForgivingMixin {
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V"))
    private void permalan$live(Minecraft self, Operation<Void> tick) {
        if (Seamless.isOn()) Seamless.live(() -> tick.call(self));
        else tick.call(self);
    }

    //? if >=26.1 {
    /*@org.spongepowered.asm.mixin.Unique
    private boolean permalan$withWorld;

    @WrapOperation(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void permalan$prepare(GameRenderer renderer, net.minecraft.client.DeltaTracker time, boolean world, Operation<Void> extract) {
        permalan$withWorld = world;
        if (!Seamless.isOn()) {
            extract.call(renderer, time, world);
            return;
        }
        Seamless.draw(world, with -> {
            permalan$withWorld = with;
            extract.call(renderer, time, with);
        });
    }

    *///?}
    //? if >=26.3 {
    /*@WrapOperation(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"))
    private void permalan$draw(GameRenderer renderer, Operation<Void> draw) {
        if (!Seamless.isOn()) {
            draw.call(renderer);
            return;
        }
        Seamless.draw(permalan$withWorld, with -> {
            if (permalan$withWorld && !with) renderer.extract(((Minecraft) (Object) this).getDeltaTracker(), false);
            draw.call(renderer);
        });
    }
    *///?} else if >=26.1 {
    /*@WrapOperation(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void permalan$draw(GameRenderer renderer, net.minecraft.client.DeltaTracker time, boolean world, Operation<Void> draw) {
        if (!Seamless.isOn()) {
            draw.call(renderer, time, world);
            return;
        }
        Seamless.draw(permalan$withWorld, with -> {
            if (permalan$withWorld && !with) renderer.extract(time, false);
            draw.call(renderer, time, with);
        });
    }
    *///?} else if >=1.21 {
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void permalan$draw(GameRenderer renderer, net.minecraft.client.DeltaTracker time, boolean world, Operation<Void> draw) {
        if (Seamless.isOn()) Seamless.draw(world, with -> draw.call(renderer, time, with));
        else draw.call(renderer, time, world);
    }
    //?} else {
    /*@WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render(FJZ)V"))
    private void permalan$draw(GameRenderer renderer, float time, long since, boolean world, Operation<Void> draw) {
        if (Seamless.isOn()) Seamless.draw(world, with -> draw.call(renderer, time, since, with));
        else draw.call(renderer, time, since, world);
    }
    *///?}
}
