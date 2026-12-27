// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan

import dev.hopline.HookRegistration
import dev.hopline.util.Hashing
//? if >=1.17 {
import org.slf4j.LoggerFactory
//?} else
/*import org.apache.logging.log4j.LogManager*/
import java.util.function.Supplier

object PermaLan {
    const val MOD_ID = "permalan"
    //? if >=1.17 {
    val LOG = LoggerFactory.getLogger("PermaLAN")
    //?} else
    /*val LOG = LogManager.getLogger("PermaLAN")*/

    val CLIENT_ONLY_MODS = setOf(
        // Network/performance mods that are optional on each side (never required by the world).
        "krypton", "hopline",
        "sodium", "iris", "embeddium", "oculus", "rubidium", "modmenu",
        "xaerominimap", "xaerominimapfair", "xaeroworldmap", "xaerolib", "journeymap",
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

    /**
     * Libraries and performance/fix mods that add no blocks, items or world generation: nothing of theirs is
     * stored in the world, and the loader itself refuses to start a mod whose library is missing or too old.
     * Never compared, on any loader. Do NOT add a "library" that has content of its own (moonlight,
     * sophisticatedcore, bclib, ftblibrary, lithostitched, patchouli, trinkets/curios…): losing it loses things.
     */
    val TECHNICAL_MODS = setOf(
        // Loader APIs and language providers
        "fabric-api", "fabric", "fabric_api", "quilted_fabric_api", "qsl", "connectormod", "connectorextras",
        "fabric-language-kotlin", "kotlinforforge", "fabric-language-scala", "scalable-cats-force",
        "forgeconfigapiport", "forgeconfigapi", "cardinal-components", "mixinextras", "mixinsquared",
        // Libraries
        "architectury", "athena", "balm", "biolith", "bookshelf", "cerbons_api", "cicada", "collective",
        "configurable", "configureddefaults", "corgilib", "coroutil", "creativecore", "cristellib", "cupboard",
        "anvianslib", "deimos", "everlastingutils", "fusion", "fzzy_config", "geckolib", "glitchcore", "iceberg",
        "ichunutil", "jamlib", "kiwi", "konkrete", "libjf", "libz", "melody", "midnightlib", "monolib", "mossylib",
        "mru", "necronomicon", "octolib", "os_cobblemon_library", "owo", "pandalib", "placeholder-api",
        "playeranimator", "pneumonocore", "prickle", "puzzleslib", "rctapi", "resourcefulconfig", "resourcefullib",
        "sodiumoptionsapi", "supermartijn642configlib", "supermartijn642corelib", "tcdcommons", "tim_core", "tlib",
        "toadlib", "txnilib", "wunderlib", "yungsapi",
        // Performance, fixes and diagnostics
        "alternate-current", "chunksending", "connectivity", "crash_assistant", "debugify", "fastasyncworldsave",
        "faster-random", "lmft", "logbegone", "memorysettings", "mixintrace", "neruina", "netherportalfix",
        "nochatreports", "noisium", "notenoughcrashes", "packanalytics", "scalablelux", "smoothchunk", "spark",
        "stackdeobfuscator",
        // Minecraft 1.12.2
        "mixinbooter", "configanytime", "fermiumbooter", "forgelin", "forgelin_continuous", "foamfix", "foamfixcore",
        "loliasm", "phosphor-lighting", "universaltweaks", "vintagefix",
    )

    @JvmField
    var installedModsProvider: () -> List<dev.permalan.mods.InstalledMod> = { emptyList() }

    fun installedMods(): List<dev.permalan.mods.InstalledMod> = try {
        installedModsProvider()
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Mods that call themselves a library and really add nothing to a world. The label alone is not enough:
     * some mods with blocks and items use it too, and those must still be compared.
     */
    private fun libraryModIds(): Set<String> =
        installedMods().filter { it.declaresLibrary && !dev.permalan.mods.ModContent.touchesWorld(it.id) }
            .map { it.id }.toSet()

    /** Everything that is left out of a mod comparison on this side: client-only, bundled and technical mods. */
    fun neverComparedModIds(): Set<String> = clientOnlyModIds() + nestedModIds() + libraryModIds() + TECHNICAL_MODS

    /** Loader-detected client-only mods (Fabric `environment: client`, NeoForge client-side displayTest). */
    @JvmField
    var clientOnlyModIdsProvider: () -> Set<String> = { emptySet() }

    /** Mods left out of the world's mod list and of every mod comparison: the built-in list plus the loader's. */
    fun clientOnlyModIds(): Set<String> = try {
        CLIENT_ONLY_MODS + clientOnlyModIdsProvider()
    } catch (_: Exception) {
        CLIENT_ONLY_MODS
    }

    /**
     * The mods this side knows nobody has to match, recorded in the world's mods.json for the other players
     * (1.3.0+ ignores whatever is listed there): the loader's client-only mods and the installed libraries.
     */
    fun detectedIgnorableModIds(): Set<String> {
        val client = try {
            clientOnlyModIdsProvider()
        } catch (_: Exception) {
            emptySet()
        }
        val technical = modListProvider().map { it.substringBefore('@') }.filter { it in TECHNICAL_MODS }
        return client + libraryModIds() + technical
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
    @Volatile private var skinAccessRegistration: HookRegistration? = null

    fun init(platform: String) {
        LOG.info("PermaLAN init on {}", platform)
        // Hopline (required, separate mod) runs the network side; PermaLAN adds permalan1: invites and permanent worlds.
        // Update notices for PermaLAN come from Hopline's checker (one GitHub request a day, opt-out in World Settings).
        dev.hopline.update.UpdateChecker.register("permalan", "PermaLAN", "Gnevoo/permalan", "permalan")
        dev.hopline.invite.InviteSchemes.register(dev.permalan.client.ServerListBridge)
        inviteHandledElsewhereRegistration = dev.hopline.HoplineHooks.registerInviteHandledElsewhere { server ->
            dev.permalan.client.PermaLanClient.isPermanentWorld(server)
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
        skinAccessRegistration = dev.hopline.players.PlayerHooks.registerSkinAccess { player ->
            dev.permalan.access.HostAccess.skinAccess(player)
        }
        // PermaLAN's host source and sections for Hopline's world status screen (kept, never closed).
        // Everyone's skin is synced in a permanent world, whatever the route: heads in the Tab list.
        dev.hopline.client.TabHeads.register { dev.permalan.client.ActiveJoin.current() != null }
        dev.permalan.client.ui.PermaLanStatus.register()
    }

    fun modsHash(): String {
        return Hashing.sha256Hex(modListProvider().sorted().joinToString("\n"))
    }
}
