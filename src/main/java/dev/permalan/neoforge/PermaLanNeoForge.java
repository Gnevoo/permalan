// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.neoforge;

import dev.permalan.PermaLan;

import dev.permalan.client.PermaLanClient;
import net.minecraft.commands.Commands;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = PermaLan.MOD_ID, dist = Dist.CLIENT)
public class PermaLanNeoForge {

    public PermaLanNeoForge(IEventBus eventBus) {
        PermaLan.setModList(() -> ModList.get().getMods().stream()
            .map(mod -> mod.getModId() + "@" + mod.getVersion())
            .toList());
        // B56: a mod whose displayTest ignores the server's version is client-side (minimaps, shaders, HUD…).
        PermaLan.clientOnlyModIdsProvider = () -> ModList.get().getMods().stream()
            .filter(mod -> {
                try {
                    return mod.getConfig().getConfigElement("displayTest")
                        .map(v -> {
                            String s = String.valueOf(v);
                            return s.equals("IGNORE_ALL_VERSION") || s.equals("IGNORE_SERVER_VERSION");
                        })
                        .orElse(false);
                } catch (RuntimeException e) {
                    return false;
                }
            })
            .map(mod -> mod.getModId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.installedModsProvider = () -> ModList.get().getMods().stream()
            .map(mod -> new dev.permalan.mods.InstalledMod(mod.getModId(), mod.getDisplayName(),
                java.util.List.of(mod.getOwningFile().getFile().getFilePath()), false))
            .toList();
        // Mods bundled inside another mod's jar come and go with it: only the outer mod is compared.
        PermaLan.nestedModIdsProvider = () -> ModList.get().getMods().stream()
            .filter(mod -> {
                try {
                    return mod.getOwningFile().getFile().getDiscoveryAttributes().parent() != null;
                } catch (RuntimeException e) {
                    return false;
                }
            })
            .map(mod -> mod.getModId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.versionProvider = () -> ModList.get().getModContainerById(PermaLan.MOD_ID)
            .map(c -> c.getModInfo().getVersion().toString()).orElse(null);
        PermaLan.INSTANCE.init("neoforge");
        PermaLanNeoForgeNet.register(eventBus);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
    }

    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
            Commands.literal("permalan")
                // Only whoever runs the world (the current host) may use /permalan; guests don't see it.
                .requires(src -> PermaLanClient.isLocalHost())
                .then(Commands.literal("enable").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> PermaLanClient.enable(), false);
                    return 1;
                }))
                .then(Commands.literal("status").executes(ctx -> {
                    PermaLanClient.openStatus();
                    return 1;
                }))
                .then(Commands.literal("address").executes(ctx -> {
                    PermaLanClient.address();
                    return 1;
                }))
                .then(Commands.literal("invite").executes(ctx -> {
                    PermaLanClient.invite();
                    return 1;
                }))
                .then(Commands.literal("sync").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> PermaLanClient.syncNow(), false);
                    return 1;
                }))
        );
    }
}
