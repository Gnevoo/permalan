// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.access.HostAccess;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** In a permanent world the creator decides who has commands, not who hosts nor the world's cheats. */
@Mixin(MinecraftServer.class)
public abstract class ProfilePermissionsMixin {
    //? if >=1.21.11 {
    /*@Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void permalan$worldPermissions(net.minecraft.server.players.NameAndId player,
            CallbackInfoReturnable<net.minecraft.server.permissions.LevelBasedPermissionSet> cir) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        Integer level = HostAccess.commandLevel(server, player.id(), server.isSingleplayerOwner(player));
        if (level != null) {
            cir.setReturnValue(net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(
                net.minecraft.server.permissions.PermissionLevel.byId(level)));
        }
    }
    *///?} else if >=1.21.9 {
    /*@Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void permalan$worldPermissions(net.minecraft.server.players.NameAndId player, CallbackInfoReturnable<Integer> cir) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        Integer level = HostAccess.commandLevel(server, player.id(), server.isSingleplayerOwner(player));
        if (level != null) cir.setReturnValue(level);
    }
    *///?} else {
    @Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void permalan$worldPermissions(com.mojang.authlib.GameProfile player, CallbackInfoReturnable<Integer> cir) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        Integer level = HostAccess.commandLevel(server, player.getId(), /*? if >=1.14 {*/server.isSingleplayerOwner(player)/*?} else {*//*player.getName().equalsIgnoreCase(server.getSingleplayerName())*//*?}*/);
        if (level != null) cir.setReturnValue(level);
    }
    //?}
}
