// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.neoforge;

import dev.permalan.PermaLan;
import dev.permalan.link.Link;
import dev.permalan.link.LinkPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;

/** PermaLAN's own network payload; skins, passwords and identities are Hopline's. */
final class PermaLanNeoForgeNet {
    private PermaLanNeoForgeNet() {}

    static void register(IEventBus modBus) {
        modBus.addListener(PermaLanNeoForgeNet::onRegisterPayloads);

        // Two-way binary link (permalan:link): both sides check hasChannel before sending.
        Link.transport = new Link.Transport() {
            @Override
            public boolean toGuest(ServerPlayer player, LinkPayload payload) {
                var connection = player.connection;
                if (connection == null || !connection.hasChannel(LinkPayload.TYPE)) return false;
                connection.send(payload);
                return true;
            }

            @Override
            public boolean toHost(LinkPayload payload) {
                var connection = Minecraft.getInstance().getConnection();
                if (connection == null || !connection.hasChannel(LinkPayload.TYPE)) return false;
                connection.send(payload);
                return true;
            }
        };
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(PermaLan.MOD_ID).optional();
        registrar.playToClient(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p));
        IPayloadHandler<LinkPayload> onHost = (p, ctx) -> ctx.enqueueWork(() -> Link.receivedFromGuest((ServerPlayer) ctx.player(), p));
        IPayloadHandler<LinkPayload> onGuest = (p, ctx) -> ctx.enqueueWork(() -> Link.receivedFromHost(p));
        //? if >=1.21.9 {
        /*registrar.playBidirectional(LinkPayload.TYPE, LinkPayload.STREAM_CODEC, onHost, onGuest);
        *///?} else {
        registrar.playBidirectional(LinkPayload.TYPE, LinkPayload.STREAM_CODEC, (p, ctx) ->
            (ctx.player() instanceof ServerPlayer ? onHost : onGuest).handle(p, ctx));
        //?}
    }
}
