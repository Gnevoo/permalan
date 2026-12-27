// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets PermaLAN set the server-list favicon of a running world without restarting it.
 *  MinecraftServer.statusIcon is a nullable ServerStatus.Favicon; the status sends Optional.ofNullable(statusIcon). */
@Mixin(MinecraftServer.class)
public interface MinecraftServerStatusIconAccessor {
    //? if >=1.19.4 {
    @Accessor("statusIcon")
    ServerStatus.Favicon getStatusIcon();

    @Accessor("statusIcon")
    void setStatusIcon(ServerStatus.Favicon icon);
    //?} else {
    /*// Before 1.19.4 the icon is part of the status itself, which has a setter.
    @Accessor("status")
    ServerStatus permalan$status();
    *///?}
}
