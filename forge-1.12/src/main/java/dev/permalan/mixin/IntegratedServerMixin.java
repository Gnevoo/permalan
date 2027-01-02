// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.google.common.util.concurrent.Futures;
import dev.permalan.client.PermaLanClient;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void permalan$onCreated(CallbackInfo ci) {
        PermaLanClient.onIntegratedServerCreated((IntegratedServer) (Object) this);
    }

    /** level.dat is read here, long after the server object was created. */
    @Inject(method = "loadAllWorlds", at = @At("RETURN"))
    private void permalan$onWorldsLoaded(CallbackInfo ci) {
        PermaLanClient.onWorldsLoaded((IntegratedServer) (Object) this);
    }

    /** It returns the port, or null when it could not be opened. */
    @Inject(method = "shareToLAN", at = @At("RETURN"))
    private void permalan$onShareToLan(GameType type, boolean cheats, CallbackInfoReturnable<String> cir) {
        String port = cir.getReturnValue();
        if (port != null) PermaLanClient.onLanOpened((IntegratedServer) (Object) this, Integer.parseInt(port));
    }

    /**
     * "Save and Quit" asks the server to let the players go and waits for it. The server stops by itself when its owner
     * leaves, so it may be stopping already: it never gets to that task and the game stayed frozen for good.
     */
    @Redirect(method = "initiateShutdown", require = 0, at = @At(value = "INVOKE", target = "Lcom/google/common/util/concurrent/Futures;getUnchecked(Ljava/util/concurrent/Future;)Ljava/lang/Object;", remap = false))
    private Object permalan$waitUnlessStopped(Future<?> task) {
        boolean interrupted = false;
        try {
            while (!task.isDone()) {
                if (((IntegratedServer) (Object) this).isServerStopped()) return null;
                try {
                    task.get(50, TimeUnit.MILLISECONDS);
                } catch (TimeoutException stillWaiting) {
                    // look again whether the server has stopped
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (Exception failed) {
                    break; // getUnchecked reports it as always
                }
            }
            return Futures.getUnchecked(task);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
