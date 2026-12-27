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

    //? if <1.21.11 {
    /**
     * While the player is still in the old host's world, their connection there is not one to this server. ModernFix
     * keeps it paused until the player is in, and a paused server with a connection does not look after any new one.
     */
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "tickServer", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;getConnection()Lnet/minecraft/client/multiplayer/ClientPacketListener;"))
    private net.minecraft.client.multiplayer.ClientPacketListener permalan$notHere(net.minecraft.client.Minecraft mc,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<net.minecraft.client.multiplayer.ClientPacketListener> connection) {
        return dev.permalan.handoff.Seamless.getOpensOwn() ? null : connection.call(mc);
    }
    //?}

    //? if <26.2 {
    /**
     * Minecraft does this on the client's thread. Mods that ask the server's thread who may use a command, like Open
     * Parties and Claims, make the player wait for it once for each of them.
     */
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "publishServer", require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/Commands;sendCommands(Lnet/minecraft/server/level/ServerPlayer;)V"))
    private void permalan$sendThere(net.minecraft.commands.Commands commands, net.minecraft.server.level.ServerPlayer player,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> send) {
        if (dev.permalan.handoff.Curtain.isUp()) ((IntegratedServer) (Object) this).execute(() -> send.call(commands, player));
        else send.call(commands, player);
    }
    //?}

    /**
     * Vanilla LAN forces the published game mode on everyone who joins. In a permanent world the
     * host rotates, so players keep their own saved mode, as on a dedicated server; new players get
     * the world's default mode.
     */
    @Inject(method = "getForcedGameType", at = @At("HEAD"), cancellable = true)
    private void permalan$keepOwnGameMode(CallbackInfoReturnable<GameType> cir) {
        if (PermaLanClient.isPermanentWorld((IntegratedServer) (Object) this)) {
            cir.setReturnValue(null);
        }
    }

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
