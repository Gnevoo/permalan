// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Curtain;
import dev.permalan.handoff.Seamless;
import dev.permalan.handoff.Skippable;
import java.util.concurrent.Future;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Leaving a world waits until the game has worked out, in the background, what can be seen in it. While the player's
 * own next world opens that stands in a queue behind everything the new world needs, for up to a second, and nobody
 * will look at the result.
 */
//? if >=1.20.5 {
@Mixin(value = net.minecraft.client.renderer.SectionOcclusionGraph.class, priority = 1500)
//?} else
//@Mixin(value = net.minecraft.client.renderer.LevelRenderer.class, priority = 1500)
public abstract class SeamlessOcclusionMixin {
    @Unique private Skippable permalan$queued;

    // Mods that draw the world their own way replace these methods, and with them the wait. Without the priority above
    // theirs the game would not even start with them: Sodium on 1.20.1, for one.
    //? if >=1.21.2 {
    /*@ModifyArg(method = "scheduleFullUpdate", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;runAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"), index = 0)
    *///?} else if >=1.20.5 {
    @ModifyArg(method = "scheduleFullUpdate", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/concurrent/ExecutorService;submit(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"), index = 0)
    //?} else
    //@ModifyArg(method = "setupRender", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/concurrent/ExecutorService;submit(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;"), index = 0)
    private Runnable permalan$queue(Runnable work) {
        return permalan$queued = new Skippable(work);
    }

    //? if >=1.20.5 {
    @WrapOperation(method = "waitAndReset", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/concurrent/Future;get()Ljava/lang/Object;"))
    //?} else
    //@WrapOperation(method = "allChanged", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/concurrent/Future;get()Ljava/lang/Object;"))
    private Object permalan$dontWait(Future<?> done, Operation<Object> get) {
        Skippable queued = permalan$queued;
        if (queued != null && (Seamless.getChanging() || Curtain.isUp()) && queued.skip()) return null;
        return get.call(done);
    }
}
