// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

/** Only before 1.21.9, where the game does not keep the services a server needs. */
@Mixin(Minecraft.class)
public interface MinecraftAuthAccessor {
    //? if <1.21.9 {
    @org.spongepowered.asm.mixin.gen.Accessor("authenticationService")
    com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService permalan$authentication();
    //?}
}
