// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.hopline.compat.PayloadRoutes;
import dev.permalan.PermaLan;
import dev.permalan.access.AccessPayload;
import dev.permalan.access.GuestAccess;
import dev.permalan.client.GuestLink;
import dev.permalan.join.WorldInfoPayload;
import io.netty.buffer.ByteBuf;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.handshake.NetworkDispatcher;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

/** Tells a guest which permanent world it is in and what it may do there. Guests without PermaLAN are never sent anything. */
final class PermaLanForgeNet {
    private static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(PermaLan.MOD_ID);

    /** A channel of its own: on the other one, a PermaLAN that does not know the message would be disconnected. */
    private static final SimpleNetworkWrapper ACCESS = NetworkRegistry.INSTANCE.newSimpleChannel(PermaLan.MOD_ID + "_access");

    private PermaLanForgeNet() {}

    static void register() {
        CHANNEL.registerMessage((message, context) -> {
            Minecraft.getMinecraft().addScheduledTask(() -> GuestLink.onWorldInfo(message.payload));
            return null;
        }, WorldInfo.class, 0, Side.CLIENT);
        ACCESS.registerMessage((message, context) -> {
            GuestAccess.onAccess(message.payload);
            return null;
        }, Access.class, 0, Side.CLIENT);
        PayloadRoutes.register(AccessPayload.ID, (player, payload, write) -> {
            if (isPresent(player)) ACCESS.sendTo(new Access((AccessPayload) payload), player);
        });
        PayloadRoutes.register(WorldInfoPayload.ID, (player, payload, write) -> {
            if (isPresent(player)) CHANNEL.sendTo(new WorldInfo((WorldInfoPayload) payload), player);
        });
    }

    /** Whether this player's game has PermaLAN. The host's own has. */
    private static boolean isPresent(EntityPlayerMP player) {
        if (player.connection == null) return false;
        if (player.connection.netManager.isLocalChannel()) return true;
        NetworkDispatcher dispatcher = NetworkDispatcher.get(player.connection.netManager);
        return dispatcher != null && dispatcher.getModList() != null && dispatcher.getModList().containsKey(PermaLan.MOD_ID);
    }

    public static final class WorldInfo implements IMessage {
        WorldInfoPayload payload;

        /** Forge creates it with this one and then reads it. */
        public WorldInfo() {}

        WorldInfo(WorldInfoPayload payload) {
            this.payload = payload;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            payload = WorldInfoPayload.read(new PacketBuffer(buf));
        }

        @Override
        public void toBytes(ByteBuf buf) {
            payload.write(new PacketBuffer(buf));
        }
    }

    public static final class Access implements IMessage {
        AccessPayload payload;

        public Access() {}

        Access(AccessPayload payload) {
            this.payload = payload;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            payload = AccessPayload.read(new PacketBuffer(buf));
        }

        @Override
        public void toBytes(ByteBuf buf) {
            payload.write(new PacketBuffer(buf));
        }
    }
}
