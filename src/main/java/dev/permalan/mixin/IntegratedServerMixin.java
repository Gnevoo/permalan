// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin {

    @Inject(method = "<init>", at = @At("TAIL"))
    private void permalan$onCreated(CallbackInfo ci) {
        PermaLanClient.onIntegratedServerCreated((IntegratedServer) (Object) this);
    }

    // 26.2+ funnels every LAN publish (the vanilla screen and the overloads) through (scope, port)
    //? if >=26.2 {
    /*@Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("RETURN"))
    private void permalan$onPublishServer(net.minecraft.server.MinecraftServer.MultiplayerScope scope, int port, CallbackInfoReturnable<Boolean> cir) {
    *///?} else {
    @Inject(method = "publishServer", at = @At("RETURN"))
    private void permalan$onPublishServer(GameType gameMode, boolean cheats, int port, CallbackInfoReturnable<Boolean> cir) {
    //?}
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            PermaLanClient.onLanOpened((IntegratedServer) (Object) this, port);
        }
    }

    /**
     * Vanilla LAN forces the published game mode on everyone who joins. In a permanent world the
     * host rotates, so players keep their own saved mode, as on a dedicated server; new players get
     * the world's default mode.
     */
    //? if >=1.17 {
    @Inject(method = "getForcedGameType", at = @At("HEAD"), cancellable = true)
    private void permalan$keepOwnGameMode(CallbackInfoReturnable<GameType> cir) {
        if (PermaLanClient.isPermanentWorld((IntegratedServer) (Object) this)) {
            cir.setReturnValue(null);
        }
    }
    //?}

    // 26.3+ ignores the guests' command access unless the world itself allows commands, so in a world
    // created without cheats "Commands for everyone" gave commands to nobody, not even the host. Older
    // versions give them to everyone; do the same here without changing the world's own setting.
    //? if >=26.3 {
    /*@Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void permalan$commandsForEveryone(net.minecraft.server.players.NameAndId player,
            CallbackInfoReturnable<net.minecraft.server.permissions.LevelBasedPermissionSet> cir) {
        IntegratedServer server = (IntegratedServer) (Object) this;
        if (!server.getGuestCommandAccess() || server.getWorldData().isAllowCommands()) return;
        if (!dev.permalan.world.WorldSettingsApplier.commandsForEveryone(server)) return;
        cir.setReturnValue(server.isSingleplayerOwner(player)
            ? net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER
            : net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER);
    }
    *///?}
}
