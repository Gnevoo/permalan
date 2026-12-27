// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.fabric;

import dev.permalan.mods.InstalledMod;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.CustomValue;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import dev.permalan.PermaLan;

import dev.permalan.client.PermaLanClient;
import dev.permalan.link.Link;
import dev.permalan.link.LinkPayload;
import io.netty.buffer.Unpooled;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
//? if >=1.20.5
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModEnvironment;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

public class PermaLanFabric implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        PermaLan.setModList(() -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getMetadata().getEnvironment() != ModEnvironment.CLIENT)
            .map(mod -> mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString())
            .toList());
        PermaLan.clientOnlyModIdsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getMetadata().getEnvironment() == ModEnvironment.CLIENT)
            .map(mod -> mod.getMetadata().getId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.installedModsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .map(mod -> new InstalledMod(mod.getMetadata().getId(), mod.getMetadata().getName(), rootsOf(mod), declaresLibrary(mod)))
            .toList();
        PermaLan.nestedModIdsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getContainingMod().isPresent())
            .map(mod -> mod.getMetadata().getId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.versionProvider = () -> FabricLoader.getInstance().getModContainer(PermaLan.MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
        PermaLan.INSTANCE.init("fabric");

        // Two-way binary link (permalan:link): install the sender and the receivers on both sides.
        Link.transport = new Link.Transport() {
            @Override
            public boolean toGuest(ServerPlayer player, LinkPayload payload) {
                //? if >=1.20.5 {
                if (!ServerPlayNetworking.canSend(player, LinkPayload.TYPE)) return false;
                ServerPlayNetworking.send(player, payload);
                return true;
                //?} else {
                /*if (!ServerPlayNetworking.canSend(player, LinkPayload.ID)) return false;
                FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
                payload.write(buf);
                ServerPlayNetworking.send(player, LinkPayload.ID, buf);
                return true;
                *///?}
            }

            @Override
            public boolean toHost(LinkPayload payload) {
                //? if >=1.20.5 {
                boolean canSend;
                try {
                    canSend = ClientPlayNetworking.canSend(LinkPayload.TYPE);
                } catch (RuntimeException e) {
                    return false;
                }
                if (!canSend) return false;
                ClientPlayNetworking.send(payload);
                return true;
                //?} else {
                /*boolean canSend;
                try {
                    canSend = ClientPlayNetworking.canSend(LinkPayload.ID);
                } catch (RuntimeException e) {
                    return false;
                }
                if (!canSend) return false;
                FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
                payload.write(buf);
                ClientPlayNetworking.send(LinkPayload.ID, buf);
                return true;
                *///?}
            }
        };

        //? if >=1.20.5 {
        PayloadTypeRegistry.playC2S().register(LinkPayload.TYPE, LinkPayload.STREAM_CODEC);
        PayloadTypeRegistry.playS2C().register(LinkPayload.TYPE, LinkPayload.STREAM_CODEC);
        ServerPlayNetworking.registerGlobalReceiver(LinkPayload.TYPE, (p, ctx) -> {
            ServerPlayer player = ctx.player();
            ctx.server().execute(() -> Link.receivedFromGuest(player, p));
        });
        ClientPlayNetworking.registerGlobalReceiver(LinkPayload.TYPE, (p, ctx) ->
            ctx.client().execute(() -> Link.receivedFromHost(p)));
        //?} else {
        /*ServerPlayNetworking.registerGlobalReceiver(LinkPayload.ID, (server, player, handler, buf, sender) -> {
            // Read the bytes before switching threads: the buffer is released once the handler returns.
            LinkPayload p = LinkPayload.read(buf);
            server.execute(() -> Link.receivedFromGuest(player, p));
        });
        ClientPlayNetworking.registerGlobalReceiver(LinkPayload.ID, (client, handler, buf, sender) -> {
            LinkPayload p = LinkPayload.read(buf);
            client.execute(() -> Link.receivedFromHost(p));
        });
        *///?}

        //? if >=1.20.5 {
        PayloadTypeRegistry.playS2C().register(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.TYPE, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p));
        //?} else {
        /*ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.ID, (client, handler, buf, sender) -> {
            dev.permalan.join.WorldInfoPayload p = dev.permalan.join.WorldInfoPayload.read(buf);
            dev.permalan.client.GuestLink.onWorldInfo(p);
        });
        *///?}
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                ClientCommandManager.literal("permalan")
                    // Only whoever runs the world (the current host) may use /permalan; guests don't see it.
                    .requires(src -> PermaLanClient.isLocalHost())
                    .then(ClientCommandManager.literal("enable").executes(ctx -> {
                        ctx.getSource().sendFeedback(PermaLanClient.enable());
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("status").executes(ctx -> {
                        PermaLanClient.openStatus();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("address").executes(ctx -> {
                        PermaLanClient.address();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("invite").executes(ctx -> {
                        PermaLanClient.invite();
                        return 1;
                    }))
                    .then(ClientCommandManager.literal("sync").executes(ctx -> {
                        ctx.getSource().sendFeedback(PermaLanClient.syncNow());
                        return 1;
                    }))
            )
        );
    }

    /** The mod's own files plus those of the mods bundled in it (some mods are only a wrapper). */
    private static List<Path> rootsOf(ModContainer mod) {
        List<Path> roots = new ArrayList<>(mod.getRootPaths());
        for (ModContainer inner : mod.getContainedMods()) roots.addAll(rootsOf(inner));
        return roots;
    }

    /** Mod Menu's "library" badge, in its current and its old form. */
    private static boolean declaresLibrary(ModContainer mod) {
        try {
            CustomValue legacy = mod.getMetadata().getCustomValue("modmenu:api");
            if (legacy != null && legacy.getType() == CustomValue.CvType.BOOLEAN && legacy.getAsBoolean()) return true;
            CustomValue menu = mod.getMetadata().getCustomValue("modmenu");
            if (menu == null || menu.getType() != CustomValue.CvType.OBJECT) return false;
            CustomValue badges = menu.getAsObject().get("badges");
            if (badges == null || badges.getType() != CustomValue.CvType.ARRAY) return false;
            for (CustomValue badge : badges.getAsArray()) {
                if (badge.getType() == CustomValue.CvType.STRING && badge.getAsString().equals("library")) return true;
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
