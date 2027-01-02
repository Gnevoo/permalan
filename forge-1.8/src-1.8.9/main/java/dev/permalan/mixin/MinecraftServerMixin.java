// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.HostController;
import dev.permalan.client.PermaLanClient;
import dev.permalan.mc.LevelStorage;
import dev.permalan.mc.MinecraftServerAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements MinecraftServerAccessor {
    @Shadow public WorldServer[] worlds;
    @Shadow private int tickCounter;
    @Shadow private Thread serverThread;

    @Shadow
    protected abstract void saveAllWorlds(boolean silent);

    @Override
    public LevelStorage getStorageSource() {
        return new LevelStorage((MinecraftServer) (Object) this);
    }

    @Override
    public int permalan$tickCount() {
        return tickCounter;
    }

    @Override
    public Thread permalan$thread() {
        return serverThread;
    }

    @Override
    public void permalan$saveWorlds() {
        saveAllWorlds(true);
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void permalan$onStoppingServer(CallbackInfo ci) {
        // Saving pauses while the world is copied. Later versions of the game resume it by themselves for the last save
        if (worlds != null) for (WorldServer world : worlds) if (world != null) world.disableLevelSaving = false;
        if ((Object) this instanceof IntegratedServer) HostController.onServerStopping((IntegratedServer) (Object) this);
    }

    @Inject(method = "stopServer", at = @At("TAIL"))
    private void permalan$onStopServer(CallbackInfo ci) {
        if ((Object) this instanceof IntegratedServer) PermaLanClient.onServerStopped((IntegratedServer) (Object) this);
    }

    /** The players are saved just before. While a copy is being made nothing is saved, and it says nothing. */
    @Inject(method = "saveAllWorlds", at = @At("RETURN"))
    private void permalan$onSaveEverything(boolean silent, CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        if (!server.isServerRunning()) return; // the save of stopServer has its own hook
        if (worlds.length > 0 && worlds[0] != null && !worlds[0].disableLevelSaving) {
            PermaLanClient.onServerSaved(server, silent, false, false);
        }
    }
}
