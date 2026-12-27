// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** For {@link dev.permalan.handoff.Seamless}. */
@Mixin(Minecraft.class)
public interface MinecraftLoopAccessor {
    @Accessor("pendingConnection")
    net.minecraft.network.Connection permalan$pending();

    @Accessor("pendingConnection")
    void permalan$pending(net.minecraft.network.Connection connection);

    @Accessor("singleplayerServer")
    IntegratedServer permalan$server();

    @Accessor("singleplayerServer")
    void permalan$server(IntegratedServer server);

    @Accessor("isLocalServer")
    void permalan$local(boolean local);
}
