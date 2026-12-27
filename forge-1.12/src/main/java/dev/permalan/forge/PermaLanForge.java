// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.hopline.compat.legacy.GuiGraphics;
import dev.hopline.mc.BrigadierCommand;
import dev.permalan.PermaLan;
import dev.permalan.access.LinkCommand;
import dev.permalan.client.ui.CloudIndicator;
import dev.permalan.mixin.NetworkSystemAccessor;
import dev.permalan.mods.InstalledMod;
import kotlin.Unit;
import net.minecraft.network.NetworkSystem;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Forge 1.12.2 entry point. The world is hosted by an integrated server, so dedicated ones do not load it. */
@Mod(
    modid = PermaLan.MOD_ID,
    name = "PermaLAN",
    useMetadata = true,
    clientSideOnly = true,
    acceptedMinecraftVersions = "[1.12.2]",
    acceptableRemoteVersions = "*",
    dependencies = "required-after:mixinbooter;required-after:hopline@[1.3.0,)"
)
public class PermaLanForge {
    /** Parts of the loader that 1.12.2 lists as mods. */
    private static final List<String> LOADER = Arrays.asList("mcp", "FML");

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        // Without its mixins a permanent world would open and never be uploaded
        if (!NetworkSystemAccessor.class.isAssignableFrom(NetworkSystem.class)) {
            throw new IllegalStateException("PermaLAN could not change the game: MixinBooter did not load its mixins. Update MixinBooter, or remove other mods that bundle an old Mixin.");
        }
        PermaLan.setModList(() -> mods().map(mod -> mod.getModId() + "@" + mod.getVersion()).collect(Collectors.toList()));
        // B56: a mod that accepts any version on the server, or none, is client-side (minimaps, shaders, HUD…)
        PermaLan.clientOnlyModIdsProvider = () -> ids(mods().filter(PermaLanForge::clientOnly));
        PermaLan.installedModsProvider = () -> mods()
            .map(mod -> new InstalledMod(mod.getModId(), mod.getName(),
                mod.getSource() == null ? Collections.emptyList() : Collections.singletonList(mod.getSource().toPath()), false))
            .collect(Collectors.toList());
        // Mods bundled inside another mod's jar come and go with it: Forge unpacks them into this folder
        PermaLan.nestedModIdsProvider = () -> ids(mods().filter(mod -> mod.getSource() != null && mod.getSource().getPath().contains("memory_repo")));
        PermaLan.versionProvider = () -> {
            ModContainer own = Loader.instance().getIndexedModList().get(PermaLan.MOD_ID);
            return own == null ? null : own.getVersion();
        };
        PermaLan.INSTANCE.init("forge");
        PermaLanForgeNet.register();
        MinecraftForge.EVENT_BUS.register(this);
        ClientCommandHandler.instance.registerCommand(new PermaLanCommand());
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new BrigadierCommand(LinkCommand.NAME, dispatcher -> {
            LinkCommand.INSTANCE.register(dispatcher);
            return Unit.INSTANCE;
        }));
    }

    private static Stream<ModContainer> mods() {
        return Loader.instance().getActiveModList().stream().filter(mod -> !LOADER.contains(mod.getModId()));
    }

    private static Set<String> ids(Stream<ModContainer> mods) {
        return mods.map(ModContainer::getModId).collect(Collectors.toSet());
    }

    private static boolean clientOnly(ModContainer mod) {
        Mod about = mod.getMod() == null ? null : mod.getMod().getClass().getAnnotation(Mod.class);
        return about != null && (about.clientSideOnly() || about.acceptableRemoteVersions().equals("*"));
    }

    @SubscribeEvent
    public void onHud(RenderGameOverlayEvent.Post event) {
        if (event.getType() == RenderGameOverlayEvent.ElementType.ALL) CloudIndicator.draw(new GuiGraphics());
    }
}
