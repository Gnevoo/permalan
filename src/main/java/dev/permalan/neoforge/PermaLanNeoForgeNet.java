// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.neoforge;

import dev.permalan.PermaLan;
import dev.permalan.access.AccessPayload;
import dev.permalan.access.GuestAccess;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** PermaLAN's own network payloads; skins, passwords and identities are Hopline's. */
final class PermaLanNeoForgeNet {
    private PermaLanNeoForgeNet() {}

    static void register(IEventBus modBus) {
        modBus.addListener(PermaLanNeoForgeNet::onRegisterPayloads);
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar(PermaLan.MOD_ID).optional()
            .playToClient(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p))
            .playToClient(AccessPayload.TYPE, AccessPayload.STREAM_CODEC, (p, ctx) -> GuestAccess.onAccess(p));
    }
}
