// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The connections of a running world; from Minecraft 1.18 on the class has a getter of its own. */
@Mixin(ServerConnectionListener.class)
public interface ServerConnectionsAccessor {
    //? if <1.18 {
    /*@Accessor("connections")
    List<Connection> permalan$connections();
    *///?}
}
