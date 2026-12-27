// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.permalan.PermaLan;

import dev.permalan.client.PermaLanClient;
import dev.permalan.client.ui.CloudIndicator;
import net.minecraft.commands.Commands;
import net.minecraftforge.api.distmarker.Dist;
//? if >=1.17 {
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
//?} else
/*import net.minecraftforge.client.event.ClientChatEvent;*/
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(PermaLan.MOD_ID)
public class PermaLanForge {

    public PermaLanForge() {
        // PermaLAN is a client-side mod (the world is hosted by an integrated server): on a
        // dedicated server it stays inert.
        if (FMLEnvironment.dist != Dist.CLIENT) return;

        PermaLan.setModList(() -> ModList.get().getMods().stream()
            .map(mod -> mod.getModId() + "@" + mod.getVersion())
            .collect(java.util.stream.Collectors.toList()));
        // B56: a mod whose displayTest ignores the server's version is client-side (minimaps, shaders, HUD…).
        PermaLan.clientOnlyModIdsProvider = () -> ModList.get().getMods().stream()
            .filter(mod -> {
                try {
                    //? if <1.17 {
                    /*// It is not in mods.toml yet: the mod registers it with this fixed text.
                    return ModList.get().getModContainerById(mod.getModId())
                        .flatMap(c -> c.getCustomExtension(net.minecraftforge.fml.ExtensionPoint.DISPLAYTEST))
                        .map(test -> net.minecraftforge.fml.network.FMLNetworkConstants.IGNORESERVERONLY.equals(test.getLeft().get()))
                        .orElse(false);
                    *///?} else {
                    return mod.getConfig().getConfigElement("displayTest")
                        .map(v -> {
                            String s = String.valueOf(v);
                            return s.equals("IGNORE_ALL_VERSION") || s.equals("IGNORE_SERVER_VERSION");
                        })
                        .orElse(false);
                    //?}
                } catch (RuntimeException e) {
                    return false;
                }
            })
            .map(mod -> mod.getModId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.installedModsProvider = () -> ModList.get().getMods().stream()
            .map(mod -> new dev.permalan.mods.InstalledMod(mod.getModId(), mod.getDisplayName(),
                java.util.Collections.singletonList(mod.getOwningFile().getFile().getFilePath()), false))
            .collect(java.util.stream.Collectors.toList());
        // Mods bundled inside another mod's jar come and go with it: only the outer mod is compared.
        PermaLan.nestedModIdsProvider = () -> ModList.get().getMods().stream()
            .filter(mod -> {
                try {
                    //? if >=1.19 {
                    return "JarInJar".equals(mod.getOwningFile().getFile().getProvider().name());
                    //?} else
                    /*return "JarInJar".equals(mod.getOwningFile().getFile().getLocator().name());*/
                } catch (RuntimeException e) {
                    return false;
                }
            })
            .map(mod -> mod.getModId())
            .collect(java.util.stream.Collectors.toSet());
        PermaLan.versionProvider = () -> ModList.get().getModContainerById(PermaLan.MOD_ID)
            .map(c -> c.getModInfo().getVersion().toString()).orElse(null);
        PermaLan.INSTANCE.init("forge");
        PermaLanForgeNet.register();
        //? if >=1.17 {
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        //?} else
        /*MinecraftForge.EVENT_BUS.addListener(this::onClientChat);*/
        MinecraftForge.EVENT_BUS.addListener(PermaLanForge::onHud);
    }

    //? if <1.17 {
    /*// Forge 1.16 has no client commands: /permalan is read from what the player sends.
    private void onClientChat(ClientChatEvent event) {
        String[] words = event.getOriginalMessage().trim().split("\\s+");
        if (!words[0].equals("/permalan") || !PermaLanClient.isLocalHost()) return;
        event.setCanceled(true);
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        mc.gui.getChat().addRecentChat(event.getOriginalMessage());
        switch (words.length == 2 ? words[1] : "") {
            case "enable": say(mc, PermaLanClient.enable()); break;
            case "status": PermaLanClient.openStatus(); break;
            case "address": PermaLanClient.address(); break;
            case "invite": PermaLanClient.invite(); break;
            case "sync": say(mc, PermaLanClient.syncNow()); break;
            default: say(mc, net.minecraft.network.chat.Component.nullToEmpty("/permalan enable | status | address | invite | sync"));
        }
    }

    private static void say(net.minecraft.client.Minecraft mc, net.minecraft.network.chat.Component text) {
        dev.permalan.compat.Compat.showInChat(mc, text);
    }
    *///?}

    //? if >=1.17 {
    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
            Commands.literal("permalan")
                // Only whoever runs the world (the current host) may use /permalan; guests don't see it.
                .requires(src -> PermaLanClient.isLocalHost())
                .then(Commands.literal("enable").executes(ctx -> {
                    reply(ctx.getSource(), PermaLanClient.enable());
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
                    reply(ctx.getSource(), PermaLanClient.syncNow());
                    return 1;
                }))
        );
    }
    //?}

    // Forge draws the HUD with a class of its own that never calls Gui.render, where GuiMixin draws the cloud
    // icon everywhere else.
    //? if >=1.20 {
    private static void onHud(net.minecraftforge.client.event.RenderGuiEvent.Post event) {
        CloudIndicator.draw(event.getGuiGraphics());
    }
    //?} else if >=1.19 {
    /*private static void onHud(net.minecraftforge.client.event.RenderGuiEvent.Post event) {
        CloudIndicator.draw(new dev.hopline.compat.legacy.GuiGraphics(event.getPoseStack()));
    }
    *///?} else {
    /*private static void onHud(net.minecraftforge.client.event.RenderGameOverlayEvent.Post event) {
        if (event.getType() == net.minecraftforge.client.event.RenderGameOverlayEvent.ElementType.ALL) {
            CloudIndicator.draw(new dev.hopline.compat.legacy.GuiGraphics(event.getMatrixStack()));
        }
    }
    *///?}

    //? if >=1.17 {
    private static void reply(net.minecraft.commands.CommandSourceStack source, net.minecraft.network.chat.Component text) {
        //? if >=1.20 {
        source.sendSuccess(() -> text, false);
        //?} else
        /*source.sendSuccess(text, false);*/
    }
    //?}
}
