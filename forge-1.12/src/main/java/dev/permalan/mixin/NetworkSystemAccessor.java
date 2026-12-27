// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.network.NetworkManager;
import net.minecraft.network.NetworkSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** The connections of a running world. */
@Mixin(NetworkSystem.class)
public interface NetworkSystemAccessor {
    @Accessor("networkManagers")
    List<NetworkManager> permalan$connections();
}
