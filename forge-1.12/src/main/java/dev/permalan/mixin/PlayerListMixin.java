// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.mojang.authlib.GameProfile;
import dev.permalan.access.HostAccess;
import dev.permalan.client.PermaLanClient;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.world.GameType;
import net.minecraft.world.storage.WorldInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Shadow @Final private MinecraftServer server;
    @Shadow private GameType gameType;

    @Unique
    private boolean permalan$isPermanent() {
        return server instanceof IntegratedServer && PermaLanClient.isPermanentWorld((IntegratedServer) server);
    }

    /** In a permanent world the creator decides who has commands, not who hosts nor the world's cheats. */
    @Inject(method = "canSendCommands", at = @At("HEAD"), cancellable = true)
    private void permalan$worldPermissions(GameProfile player, CallbackInfoReturnable<Boolean> cir) {
        boolean owner = server.isSinglePlayer() && player.getName().equalsIgnoreCase(server.getServerOwner());
        Integer level = HostAccess.commandLevel(server, player.getId(), owner);
        if (level != null) cir.setReturnValue(level > 0);
    }

    /** The host changes in a permanent world, so players keep their own game mode instead of the published one. */
    @Inject(method = "setPlayerGameTypeBasedOnOther", at = @At("HEAD"))
    private void permalan$keepOwnGameMode(CallbackInfo ci) {
        if (permalan$isPermanent()) gameType = null;
    }

    /** level.dat has the player of whoever hosted last: everyone has a file of their own, which is what counts. */
    @Redirect(method = "readPlayerDataFromFile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/storage/WorldInfo;getPlayerNBTTagCompound()Lnet/minecraft/nbt/NBTTagCompound;"))
    private NBTTagCompound permalan$ignoreLevelDatPlayer(WorldInfo info) {
        return permalan$isPermanent() ? null : info.getPlayerNBTTagCompound();
    }

    /** Forge's twin of the method above. */
    @Redirect(method = "getPlayerNBT", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/storage/WorldInfo;getPlayerNBTTagCompound()Lnet/minecraft/nbt/NBTTagCompound;", remap = true), remap = false)
    private NBTTagCompound permalan$ignoreLevelDatPlayerForForge(WorldInfo info) {
        return permalan$isPermanent() ? null : info.getPlayerNBTTagCompound();
    }
}
