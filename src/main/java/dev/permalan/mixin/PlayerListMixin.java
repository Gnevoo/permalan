// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.PermaLanClient;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.storage.WorldData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
//? if fabric || neoforge {
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
//?}

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Shadow @Final private MinecraftServer server;

    // @ModifyExpressionValue (not @Redirect): chains with other mods touching PlayerList.load, and avoids
    // MixinExtras' redirect wrapper, which crashed on Fabric Loader 0.19.3 in large packs (Limodded).
    //? if forge {
    /*// Forge 1.20.1 does not bundle MixinExtras: redirect the call with core Mixin instead.
    @Redirect(method = "load", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/WorldData;getLoadedPlayerTag()Lnet/minecraft/nbt/CompoundTag;"))
    private CompoundTag permalan$ignoreLevelDatPlayer(WorldData data) {
        CompoundTag original = data.getLoadedPlayerTag();
        if (server instanceof IntegratedServer s && PermaLanClient.isPermanentWorld(s)) return null;
        return original;
    }
    *///?} else if >=26.1 {
    /*// 26.1+: the last host's UUID is remembered and its playerdata handed to whoever hosts next.
    @ModifyExpressionValue(method = "loadPlayerData", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/WorldData;getSinglePlayerUUID()Ljava/util/UUID;"))
    private java.util.UUID permalan$ignoreLastHost(java.util.UUID original) {
        if (server instanceof IntegratedServer s && PermaLanClient.isPermanentWorld(s)) return null;
        return original;
    }
    *///?} else {
    //? if >=1.21.9 {
    /*@ModifyExpressionValue(method = "loadPlayerData", at = @At(value = "INVOKE",
    *///?} else
    @ModifyExpressionValue(method = "load", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/WorldData;getLoadedPlayerTag()Lnet/minecraft/nbt/CompoundTag;"))
    private CompoundTag permalan$ignoreLevelDatPlayer(CompoundTag original) {
        if (server instanceof IntegratedServer s && PermaLanClient.isPermanentWorld(s)) return null;
        return original;
    }
    //?}
}
