// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.permalan.PermaLan;

import dev.permalan.access.LinkCommand;
import dev.permalan.client.PermaLanCommands;
import dev.permalan.client.ui.CloudIndicator;
import net.minecraftforge.api.distmarker.Dist;
//? if >=1.18 {
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
//?} else
/*import net.minecraftforge.client.event.ClientChatEvent;*/
import net.minecraftforge.common.MinecraftForge;
//? if >=1.16 {
import net.minecraftforge.event.RegisterCommandsEvent;
//?} else
/*import net.minecraftforge.fml.event.server.FMLServerStartingEvent;*/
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
                    *///?} else if <1.18 {
                    /*return ModList.get().getModContainerById(mod.getModId())
                        .flatMap(c -> c.getCustomExtension(net.minecraftforge.fml.IExtensionPoint.DisplayTest.class))
                        .map(test -> net.minecraftforge.network.FMLNetworkConstants.IGNORESERVERONLY.equals(test.suppliedVersion().get()))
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
        //? if >=1.18 {
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        //?} else
        /*MinecraftForge.EVENT_BUS.addListener(this::onClientChat);*/
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(PermaLanForge::onHud);
    }

    //? if <1.18 {
    /*// Forge has no client commands before 1.18: /permalan is read from what the player sends.
    private void onClientChat(ClientChatEvent event) {
        if (!PermaLanCommands.run(event.getOriginalMessage())) return;
        event.setCanceled(true);
        net.minecraft.client.Minecraft.getInstance().gui.getChat().addRecentChat(event.getOriginalMessage());
    }
    *///?}

    //? if >=1.16 {
    private void onRegisterCommands(RegisterCommandsEvent event) {
        LinkCommand.INSTANCE.register(event.getDispatcher());
    }
    //?} else {
    /*private void onRegisterCommands(FMLServerStartingEvent event) {
        LinkCommand.INSTANCE.register(event.getCommandDispatcher());
    }
    *///?}

    //? if >=1.18 {
    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(PermaLanCommands.tree());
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
            //? if >=1.16 {
            CloudIndicator.draw(new dev.hopline.compat.legacy.GuiGraphics(event.getMatrixStack()));
            //?} else
            /^CloudIndicator.draw(new dev.hopline.compat.legacy.GuiGraphics());^/
        }
    }
    *///?}
}
