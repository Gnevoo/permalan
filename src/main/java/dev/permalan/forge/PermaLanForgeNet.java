// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.hopline.compat.PayloadRoutes;
import dev.permalan.PermaLan;
import dev.permalan.client.GuestLink;
import dev.permalan.join.WorldInfoPayload;
import dev.permalan.link.Link;
import dev.permalan.link.LinkPayload;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * Forge 1.20.1 does not route raw custom payload packets to mods: PermaLAN's remaining payload
 * (WorldInfoPayload — skins, passwords and identities are Hopline's) travels over a SimpleChannel.
 * Compat's sendCustomPayload goes through Hopline's PayloadRoutes, where this loader layer installs
 * the sender for the payload id.
 */
final class PermaLanForgeNet {
    private static final String VERSION = "1";

    static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(PermaLan.MOD_ID, "main"),
        () -> VERSION,
        VERSION::equals,
        VERSION::equals);

    /**
     * Two-way binary link, on its own channel and accepting a missing remote channel: a guest whose
     * PermaLAN is older (or vanilla) can still join, and simply has no link.
     */
    static final SimpleChannel LINK = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(PermaLan.MOD_ID, "link"),
        () -> "1",
        NetworkRegistry.acceptMissingOr("1"),
        NetworkRegistry.acceptMissingOr("1"));

    private PermaLanForgeNet() {}

    static void register() {
        CHANNEL.registerMessage(0, WorldInfoPayload.class,
            WorldInfoPayload::write,
            WorldInfoPayload::read,
            (p, ctx) -> {
                ctx.get().enqueueWork(() -> GuestLink.onWorldInfo(p));
                ctx.get().setPacketHandled(true);
            },
            Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        // Hopline's Compat.sendCustomPayload routes through here on Forge.
        PayloadRoutes.register(WorldInfoPayload.ID, (player, payload, write) ->
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), payload));

        // No fixed direction: serverbound when there is a sender (guest -> host), clientbound otherwise.
        LINK.registerMessage(0, LinkPayload.class,
            LinkPayload::write,
            LinkPayload::read,
            (p, ctx) -> {
                ServerPlayer sender = ctx.get().getSender();
                ctx.get().enqueueWork(() -> {
                    if (sender != null) {
                        Link.receivedFromGuest(sender, p);
                    } else {
                        Link.receivedFromHost(p);
                    }
                });
                ctx.get().setPacketHandled(true);
            });

        Link.transport = new Link.Transport() {
            @Override
            public boolean toGuest(ServerPlayer player, LinkPayload payload) {
                if (player.connection == null) return false;
                Connection connection = player.connection.connection;
                if (connection == null || !LINK.isRemotePresent(connection)) return false;
                LINK.send(PacketDistributor.PLAYER.with(() -> player), payload);
                return true;
            }

            @Override
            public boolean toHost(LinkPayload payload) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.getConnection() == null) return false;
                Connection connection = mc.getConnection().getConnection();
                if (connection == null || !LINK.isRemotePresent(connection)) return false;
                LINK.sendToServer(payload);
                return true;
            }
        };
    }
}
