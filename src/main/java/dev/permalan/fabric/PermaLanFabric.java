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
import net.fabricmc.api.ClientModInitializer;
//? if >=1.19 {
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
//?} else
/*import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;*/
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
//? if >=1.20.5
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModEnvironment;

public class PermaLanFabric implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        PermaLan.setModList(() -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getMetadata().getEnvironment() != ModEnvironment.CLIENT)
            .map(mod -> mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString())
            .collect(java.util.stream.Collectors.toList()));
        PermaLan.clientOnlyModIdsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getMetadata().getEnvironment() == ModEnvironment.CLIENT)
            .map(mod -> mod.getMetadata().getId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.installedModsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .map(mod -> new InstalledMod(mod.getMetadata().getId(), mod.getMetadata().getName(), rootsOf(mod), declaresLibrary(mod)))
            .collect(java.util.stream.Collectors.toList());
        PermaLan.nestedModIdsProvider = () -> FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getContainingMod().isPresent())
            .map(mod -> mod.getMetadata().getId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.versionProvider = () -> FabricLoader.getInstance().getModContainer(PermaLan.MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
        PermaLan.INSTANCE.init("fabric");
        //? if >=1.20.5 {
        PayloadTypeRegistry.playS2C().register(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.TYPE, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p));
        //?} else {
        /*ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.ID, (client, handler, buf, sender) -> {
            dev.permalan.join.WorldInfoPayload p = dev.permalan.join.WorldInfoPayload.read(buf);
            dev.permalan.client.GuestLink.onWorldInfo(p);
        });
        *///?}
        //? if >=1.17 {
        var command =
        //?} else
        /*com.mojang.brigadier.builder.LiteralArgumentBuilder<net.fabricmc.fabric.api.client.command.v1.FabricClientCommandSource> command =*/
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
            }));
        //? if >=1.19 {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(command));
        //?} else
        /*ClientCommandManager.DISPATCHER.register(command);*/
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
