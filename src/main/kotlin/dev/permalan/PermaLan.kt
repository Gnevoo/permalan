package dev.permalan

import dev.hopline.HookRegistration
import dev.hopline.util.Hashing
import org.slf4j.LoggerFactory
import java.util.function.Supplier

object PermaLan {
    const val MOD_ID = "permalan"
    val LOG = LoggerFactory.getLogger("PermaLAN")

    val CLIENT_ONLY_MODS = setOf(
        // Network/performance mods that are optional on each side (never required by the world).
        "krypton", "hopline",
        "sodium", "iris", "embeddium", "oculus", "rubidium", "modmenu",
        "xaerominimap", "xaerominimapfair", "xaeroworldmap", "journeymap",
        "betterf3", "entityculling", "immediatelyfast", "lambdynlights",
        "dynamiclights", "continuity", "indium", "reeses-sodium-options",
        "sodium-extra", "controlling", "mousetweaks", "appleskin", "jade",
        "wthit", "emi", "jei", "rei", "roughlyenoughitems", "skinlayers3d",
        "notenoughanimations", "fpsreducer", "cullleaves", "zoomify",
        "ok_zoomer", "shulkerboxtooltip", "inventoryprofilesnext",
        "itemscroller", "tweakeroo", "minihud", "litematica", "malilib",
        "worldedit-cui", "replaymod", "voicechat",
        // Menu mods (their packets are optional; a guest without them can still join).
        "dreamsmenu",
        // B56: more client-side mods that declare "*" (maps, rendering, HUD, sound, config UIs).
        "voxelmap", "xaeroplus", "bobby", "distanthorizons", "nvidium", "moreculling",
        "entity_texture_features", "entity_model_features", "cit-resewn", "chat_heads",
        "betterpingdisplay", "fallingleaves", "soundphysics", "sound_physics_remastered",
        "ambientsounds", "presencefootsteps", "dynamic_fps", "dynamicfps", "modernfix",
        "ferritecore", "lithium", "c2me", "starlight", "fabricskyboxes", "puzzle",
        "yet_another_config_lib_v3", "cloth-config", "cloth_config", "catalogue", "configured",
    )

    /** Loader-detected client-only mods (Fabric `environment: client`, NeoForge client-side displayTest). */
    @JvmField
    var clientOnlyModIdsProvider: () -> Set<String> = { emptySet() }

    /** Mods left out of the world's mod list and of every mod comparison: the built-in list plus the loader's. */
    fun clientOnlyModIds(): Set<String> = try {
        CLIENT_ONLY_MODS + clientOnlyModIdsProvider()
    } catch (_: Exception) {
        CLIENT_ONLY_MODS
    }

    /** Only the loader-detected client-only mods (recorded in the world's mods.json for other players). */
    fun detectedClientOnlyModIds(): Set<String> = try {
        clientOnlyModIdsProvider()
    } catch (_: Exception) {
        emptySet()
    }

    @JvmStatic
    var modListProvider: () -> List<String> = { emptyList() }

    @JvmField
    var nestedModIdsProvider: () -> Set<String> = { emptySet() }

    @JvmStatic
    fun setModList(supplier: Supplier<List<String>>) {
        modListProvider = { supplier.get() }
    }

    fun nestedModIds(): Set<String> = try {
        nestedModIdsProvider()
    } catch (e: Exception) {
        emptySet()
    }

    /** This mod's own version (from the loader), e.g. "1.0.1"; "?" if unknown. */
    @JvmField
    var versionProvider: () -> String? = { null }

    fun modVersion(): String = try {
        versionProvider() ?: modListProvider().firstOrNull { it.substringBefore('@') == MOD_ID }?.substringAfter('@') ?: "?"
    } catch (_: Exception) {
        "?"
    }

    fun worldModList(): List<String> {
        val clientOnly = clientOnlyModIds()
        return modListProvider().filter { entry ->
            val id = entry.substringBefore('@')
            id != "java" && id !in clientOnly
        }
    }

    // Hopline hook registrations, kept for the lifetime of the game (never closed).
    @Volatile private var inviteHandledElsewhereRegistration: HookRegistration? = null
    @Volatile private var authContextRegistration: HookRegistration? = null
    @Volatile private var playerJoinedRegistration: HookRegistration? = null

    fun init(platform: String) {
        LOG.info("PermaLAN init on {}", platform)
        // Hopline (required, separate mod) runs the network side; PermaLAN adds permalan1: invites and permanent worlds.
        // Update notices for PermaLAN come from Hopline's checker (one GitHub request a day, opt-out in World Settings).
        dev.hopline.update.UpdateChecker.register("permalan", "PermaLAN", "Gnevoo/permalan", "permalan")
        dev.hopline.invite.InviteSchemes.register(dev.permalan.client.ServerListBridge)
        inviteHandledElsewhereRegistration = dev.hopline.HoplineHooks.registerInviteHandledElsewhere { server ->
            dev.permalan.replica.ShadowServer.isCreating() || dev.permalan.client.PermaLanClient.isPermanentWorld(server)
        }
        // Identities, player passwords and skins belong to Hopline. A permanent world uses its cloud id as the
        // auth domain and its cached settings for passwords; plain Hopline worlds return null and fall through
        // to Hopline's own defaults.
        authContextRegistration = dev.hopline.players.PlayerHooks.registerAuthContext {
            val cloudId = dev.permalan.client.HostController.settingsContext().cloudId
            if (cloudId == null) {
                null
            } else {
                dev.hopline.players.AuthContext(
                    cloudId,
                    dev.permalan.world.WorldSettingsStore.readCache(
                        net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath(),
                        cloudId,
                    ).passwordsEnabled,
                )
            }
        }
        playerJoinedRegistration = dev.hopline.players.PlayerHooks.registerPlayerJoined { player ->
            dev.permalan.client.GuestLink.onPlayerJoined(player)
        }
        // PermaLAN's host source and sections for Hopline's world status screen (kept, never closed).
        dev.permalan.client.ui.PermaLanStatus.register()
        dev.permalan.handoff.LinkRouter.install()
        dev.permalan.handoff.SuccessorService.register()
        dev.permalan.handoff.PeerReporter.register()
        dev.permalan.handoff.HandoffHost.register()
        dev.permalan.handoff.HandoffSuccessor.register()
        dev.permalan.handoff.FastRejoin.register()
        dev.permalan.handoff.Between.register()
        dev.permalan.handoff.HostLoss.register()
    }

    fun modsHash(): String {
        return Hashing.sha256Hex(modListProvider().sorted().joinToString("\n"))
    }
}
