// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.handoff.Seamless;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.injection.At;

/**
 * See {@link dev.permalan.handoff.Seamless}. Mods look for a connection that is being made on the screen, which is not
 * there, or in the game.
 */
@Mixin(targets = "net.minecraft.client.gui.screens.ConnectScreen$1")
public abstract class SeamlessConnectionMixin {
    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private void permalan$known(Connection connection, Packet<?> packet, Operation<Void> send) {
        if (Seamless.isOn()) ((MinecraftLoopAccessor) Minecraft.getInstance()).permalan$pending(connection);
        send.call(connection, packet);
    }
}
