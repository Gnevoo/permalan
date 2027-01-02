// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import dev.permalan.forge.MixinCalls;
import dev.permalan.mc.OutsideTaskQueue;
import dev.permalan.mc.TaskQueueOwner;
import java.util.Queue;
import java.util.concurrent.FutureTask;
import net.minecraft.client.Minecraft;
import net.minecraft.world.WorldSettings;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin implements TaskQueueOwner {
    @Shadow
    @Final
    private Queue<FutureTask<?>> scheduledTasks;

    @Override
    public boolean permalan$holdsTaskQueue() {
        return Thread.holdsLock(scheduledTasks);
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void permalan$onClientTick(CallbackInfo ci) {
        OutsideTaskQueue.tick();
        PermaLanClient.onClientTick();
    }

    /** The menu's button and the window's: the game closes after this, unless it is cancelled. */
    @Inject(method = "shutdown", at = @At("HEAD"), cancellable = true)
    private void permalan$onStop(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (permalan$holdsTaskQueue()) {
            // Leaves the world first, which must not happen inside a task
            ci.cancel();
            MixinCalls.shutdownLater(mc);
        } else if (PermaLanClient.shouldDeferStop(mc)) ci.cancel();
    }

    /** Worlds bound to a PermaLAN cloud go through the join flow however they are opened. New ones have settings. */
    @Inject(method = "launchIntegratedServer", at = @At("HEAD"), cancellable = true)
    private void permalan$joinCheck(String folder, String name, WorldSettings settings, CallbackInfo ci) {
        if (settings == null && PermaLanClient.interceptOpenWorld(folder)) ci.cancel();
    }
}
