// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.fabric;

import dev.permalan.mods.InstalledMod;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.CustomValue;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import dev.permalan.PermaLan;

import dev.permalan.access.AccessPayload;
import dev.permalan.access.GuestAccess;
import dev.permalan.access.LinkCommand;
import dev.permalan.client.PermaLanCommands;
import net.fabricmc.api.ClientModInitializer;
//? if >=1.19 {
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
//?} else if >=1.16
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
        PayloadTypeRegistry.playS2C().register(AccessPayload.TYPE, AccessPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(AccessPayload.TYPE, (p, ctx) -> GuestAccess.onAccess(p));
        //?} else {
        /*ClientPlayNetworking.registerGlobalReceiver(dev.permalan.join.WorldInfoPayload.ID, (client, handler, buf, sender) -> {
            dev.permalan.join.WorldInfoPayload p = dev.permalan.join.WorldInfoPayload.read(buf);
            dev.permalan.client.GuestLink.onWorldInfo(p);
        });
        ClientPlayNetworking.registerGlobalReceiver(AccessPayload.ID, (client, handler, buf, sender) ->
            GuestAccess.onAccess(AccessPayload.read(buf)));
        *///?}
        //? if >=1.19 {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(PermaLanCommands.tree()));
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            LinkCommand.INSTANCE.register(dispatcher));
        //?} else {
        /*// Before 1.16 there are no client commands: see TypedCommandsMixin.
        //? if >=1.16
        ClientCommandManager.DISPATCHER.register(PermaLanCommands.tree());
        net.fabricmc.fabric.api.command.v1.CommandRegistrationCallback.EVENT.register((dispatcher, dedicated) ->
            LinkCommand.INSTANCE.register(dispatcher));
        *///?}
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
