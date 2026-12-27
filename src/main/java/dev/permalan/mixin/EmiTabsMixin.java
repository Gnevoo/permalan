// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Curtain;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * EMI makes its lists on a thread of its own, but fills all the creative tabs in one go on the game's thread: more than
 * two seconds in Prominence II. On the way to the next host it asks for them one by one, and the game draws in between.
 */
@Pseudo
@Mixin(targets = "dev.emi.emi.registry.EmiStackList", remap = false)
public abstract class EmiTabsMixin {
    @Unique
    private static volatile Thread permalan$oneByOne;

    @WrapOperation(
        method = "reload",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;submit(Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;", remap = true),
        require = 0, remap = false
    )
    private static CompletableFuture<?> permalan$here(Minecraft game, Supplier<?> tabs, Operation<CompletableFuture<?>> submit) {
        if (!Curtain.isSettling() || game.isSameThread()) return submit.call(game, tabs);
        permalan$oneByOne = Thread.currentThread();
        try {
            return CompletableFuture.completedFuture(tabs.get());
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        } finally {
            permalan$oneByOne = null;
        }
    }

    @WrapOperation(
        method = "*",
        at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;forEach(Ljava/util/function/Consumer;)V", remap = false),
        require = 0, remap = false
    )
    private static void permalan$each(java.util.stream.Stream<?> tabs, Consumer<Object> fill, Operation<Void> forEach) {
        if (permalan$oneByOne != Thread.currentThread()) {
            forEach.call(tabs, fill);
            return;
        }
        tabs.forEach(tab -> Minecraft.getInstance().submit(() -> fill.accept(tab)).join());
    }
}
