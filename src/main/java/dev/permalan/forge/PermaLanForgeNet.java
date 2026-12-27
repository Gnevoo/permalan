// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.hopline.compat.PayloadRoutes;
import dev.permalan.PermaLan;
import dev.permalan.access.AccessPayload;
import dev.permalan.access.GuestAccess;
import dev.permalan.client.GuestLink;
import dev.permalan.join.WorldInfoPayload;
//? if >=1.15
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * Forge 1.20.1 does not route raw custom payload packets to mods: PermaLAN's payloads
 * (skins, passwords and identities are Hopline's) travel over a SimpleChannel.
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

    private PermaLanForgeNet() {}

    static void register() {
        toGuest(0, WorldInfoPayload.class,
            WorldInfoPayload::write,
            WorldInfoPayload::read,
            (p, ctx) -> {
                ctx.get().enqueueWork(() -> GuestLink.onWorldInfo(p));
                ctx.get().setPacketHandled(true);
            });
        // An older PermaLAN logs that it does not know this one and goes on.
        toGuest(1, AccessPayload.class,
            AccessPayload::write,
            AccessPayload::read,
            (p, ctx) -> {
                ctx.get().enqueueWork(() -> GuestAccess.onAccess(p));
                ctx.get().setPacketHandled(true);
            });

        // Hopline's Compat.sendCustomPayload routes through here on Forge.
        PayloadRoutes.register(WorldInfoPayload.ID, (player, payload, write) ->
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), payload));
        PayloadRoutes.register(AccessPayload.ID, (player, payload, write) ->
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), payload));
    }

    /** Registers a message that only the host may send. */
    private static <M> void toGuest(
        int id, Class<M> type, BiConsumer<M, FriendlyByteBuf> write, Function<FriendlyByteBuf, M> read,
        BiConsumer<M, Supplier<NetworkEvent.Context>> handle
    ) {
        //? if >=1.15 {
        CHANNEL.registerMessage(id, type, write, read, handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        //?} else {
        /*// Forge does not check it yet
        CHANNEL.registerMessage(id, type, write, read, (message, context) -> {
            if (context.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT) handle.accept(message, context);
            else context.get().setPacketHandled(true);
        });
        *///?}
    }
}