// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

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

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Shadow @Final private MinecraftServer server;
    @Shadow private GameType gameType;

    @Unique
    private boolean permalan$isPermanent() {
        return server instanceof IntegratedServer && PermaLanClient.isPermanentWorld((IntegratedServer) server);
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
