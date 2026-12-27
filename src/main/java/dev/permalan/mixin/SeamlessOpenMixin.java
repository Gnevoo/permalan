// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.permalan.handoff.Seamless;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See {@link dev.permalan.handoff.Seamless}. */
@Mixin(Minecraft.class)
public abstract class SeamlessOpenMixin {
    @Shadow
    private IntegratedServer singleplayerServer;

    @Shadow
    private boolean isLocalServer;

    @Shadow
    private void runTick(boolean advanceGameTime) {}

    // ---- opening a world

    //? if >=1.21.9 {
    /*@WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;disconnectWithProgressScreen()V"))
    *///?} else if >=1.20.5 {
    @WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;disconnect()V"))
    //?} else {
    /*@WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;clearLevel()V"))
    *///?}
    private void permalan$stay(Minecraft self, Operation<Void> leave) {
        if (!Seamless.isOn()) leave.call(self);
    }

    //? if >=26.2 {
    /*@WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"))
    private void permalan$noScreen(net.minecraft.client.gui.Gui self, Screen screen, Operation<Void> show) {
    *///?} else {
    @WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;setScreen(Lnet/minecraft/client/gui/screens/Screen;)V"))
    private void permalan$noScreen(Minecraft self, Screen screen, Operation<Void> show) {
    //?}
        if (Seamless.isOn()) Seamless.outside(screen);
        else show.call(self, screen);
    }

    //? if >=26.1 {
    /*@WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;renderFrame(Z)V"))
    *///?} else
    @WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runTick(Z)V"))
    private void permalan$goOn(Minecraft self, boolean advance, Operation<Void> draw) {
        if (Seamless.isOn()) {
            isLocalServer = false;
            Seamless.inside();
            if (Seamless.mayTick(singleplayerServer)) runTick(true);
            else draw.call(self, advance);
            Seamless.outside();
        } else {
            draw.call(self, advance);
        }
    }

    //? if <1.21.9 {
    /**
     * Before that the game stands still until the server has got as far as its levels, which takes a second or two in a
     * big modpack.
     */
    @WrapOperation(method = "doWorldLoad", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;yield()V"))
    private void permalan$goOnBefore(Operation<Void> wait) {
        if (!Seamless.isOn()) {
            wait.call();
            return;
        }
        isLocalServer = false;
        runTick(false);
    }
    //?}

    // ---- being a guest meanwhile

    @Inject(method = "runTick", at = @At("HEAD"))
    private void permalan$packets(boolean advance, CallbackInfo ci) {
        Seamless.frame((Minecraft) (Object) this, true);
    }

    @org.spongepowered.asm.mixin.Unique
    private long permalan$tasksDone;

    /**
     * The game does everything that waits before it draws the next frame, and what comes in meanwhile too. In a big
     * modpack a lot comes in with a world, so for a while it draws in between: hardly ever as long as there is only the
     * picture to be seen, then as much as it works on the rest.
     */
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void permalan$inPieces(Minecraft self, Operation<Void> all) {
        dev.permalan.handoff.StillWatch.frame();
        if (!dev.permalan.handoff.Curtain.isSettling() || !(self instanceof TasksAccessor)) {
            all.call(self);
            return;
        }
        long start = System.nanoTime();
        long drawing = Math.min(start - permalan$tasksDone, 500_000_000L);
        long most = dev.permalan.handoff.Curtain.isUp() ? 1_000_000_000L : Math.max(drawing, 30_000_000L);
        while (((TasksAccessor) self).permalan$pollTask() && System.nanoTime() - start < most) {}
        permalan$tasksDone = System.nanoTime();
    }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V", shift = At.Shift.AFTER))
    private void permalan$oldWorld(boolean advance, CallbackInfo ci) {
        Seamless.frame((Minecraft) (Object) this, false);
    }

    @Inject(method = "getSingleplayerServer", at = @At("HEAD"), cancellable = true)
    private void permalan$notYet(CallbackInfoReturnable<IntegratedServer> cir) {
        if (Seamless.getHidesServer() && ((Minecraft) (Object) this).isSameThread()) cir.setReturnValue(null);
    }

    /**
     * What arrives from the new server is partly handled on its own thread. There it is the player's own: mods would
     * otherwise put a copy of its settings, "from the host", in place of the ones it is using.
     */
    @Inject(method = {"isLocalServer", "hasSingleplayerServer"}, at = @At("HEAD"), cancellable = true)
    private void permalan$ownServer(CallbackInfoReturnable<Boolean> cir) {
        if (Seamless.getOpensOwn() && singleplayerServer != null && !((Minecraft) (Object) this).isSameThread()) cir.setReturnValue(true);
    }

    //? if >=1.21.9 {
    /*private static final String permalan$LEAVE = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V";
    *///?} else if >=1.21.1 {
    private static final String permalan$LEAVE = "disconnect(Lnet/minecraft/client/gui/screens/Screen;Z)V";
    //?} else
    /*private static final String permalan$LEAVE = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V";*/

    @Inject(method = permalan$LEAVE, at = @At("HEAD"))
    private void permalan$keep(CallbackInfo ci, @Share("server") LocalRef<IntegratedServer> kept) {
        if (!Seamless.getKeepsServer()) return;
        kept.set(singleplayerServer);
        singleplayerServer = null;
    }

    @WrapOperation(method = permalan$LEAVE, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;dropAllTasks()V"))
    private void permalan$keepTasks(Minecraft self, Operation<Void> drop) {
        if (!Seamless.getChanging()) drop.call(self);
    }

    //? if >=1.21.1 {
    /** It also does everything that waits. */
    @WrapOperation(method = permalan$LEAVE, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;clearDownloadedResourcePacks()V"))
    private void permalan$keepPacks(Minecraft self, Operation<Void> clear) {
        if (!Seamless.getChanging()) clear.call(self);
    }
    //?}

    //? if neoforge {
    /*@WrapOperation(method = permalan$LEAVE, at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;firePlayerLogout(Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;Lnet/minecraft/client/player/LocalPlayer;)V"))
    private void permalan$told(net.minecraft.client.multiplayer.MultiPlayerGameMode mode, net.minecraft.client.player.LocalPlayer player, Operation<Void> tell) {
        if (!Seamless.getChanging()) tell.call(mode, player);
    }
    *///?}
    //? if forge {
    /*@WrapOperation(method = permalan$LEAVE, at = @At(value = "INVOKE", target = "Lnet/minecraftforge/client/ForgeHooksClient;firePlayerLogout(Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;Lnet/minecraft/client/player/LocalPlayer;)V", remap = false))
    private void permalan$told(net.minecraft.client.multiplayer.MultiPlayerGameMode mode, net.minecraft.client.player.LocalPlayer player, Operation<Void> tell) {
        if (!Seamless.getChanging()) tell.call(mode, player);
    }
    *///?}

    @Inject(method = permalan$LEAVE, at = @At("RETURN"))
    private void permalan$kept(CallbackInfo ci, @Share("server") LocalRef<IntegratedServer> kept) {
        if (kept.get() != null) singleplayerServer = kept.get();
    }
}
