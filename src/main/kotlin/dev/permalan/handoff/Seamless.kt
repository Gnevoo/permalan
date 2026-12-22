package dev.permalan.handoff

import dev.hopline.compat.MessageScreen
import dev.hopline.compat.currentScreen
import dev.hopline.compat.leaveWorld
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.mixin.MinecraftLoopAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * The next host stays in the old world, which stands still, while its own server starts: with many mods that takes
 * several seconds. Only then does it leave the old host and enter its world. Minecraft opens a world in one go on the
 * client thread, waiting for the server in a loop; meanwhile that loop goes on with the game.
 *
 * To the client the new server does not exist until the change, as it still is a guest. Client thread, except [isOn].
 */
object Seamless {
    private const val PICTURE_FRAMES_MILLIS = 600L

    //? if forge {
    /*private const val FORGE = true
    *///?} else
    private const val FORGE = false

    /** Forge 1.20.1 has none of the means for it. */
    private val possible = !FORGE && System.getProperty("permalan.seamless", "true").toBoolean()

    fun fits(mc: Minecraft): Boolean = possible && mc.level != null && !mc.isLocalServer

    @Volatile
    private var on = false

    /** The server of the new world is there, but the client is still a guest. */
    @JvmStatic
    val isOn: Boolean get() = on

    private var loading: Screen? = null

    /** What the player has open meanwhile. */
    private var open: Screen? = null
    private var leave: (() -> Unit)? = null

    /** [open] opens the world; [leave] is done right after leaving the old host. */
    fun open(mc: Minecraft, leave: () -> Unit, open: () -> Unit) {
        if (!fits(mc)) {
            leaveNow(mc, leave)
            return open()
        }
        this.leave = leave
        loading = null
        on = true
        try {
            open()
        } finally {
            if (on) inside()
            on = false
            this.leave = null
            loading = null
        }
    }

    private fun leaveNow(mc: Minecraft, leave: () -> Unit) {
        dev.permalan.compat.KeptJei.leaving()
        Between.leaving(mc)
        mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.opening")))
        leave()
    }

    /**
     * The screen Minecraft would show while the server starts. It takes it for granted between two frames, and so do
     * mods that look at the current screen there; for the game itself there is only what the player has open.
     */
    @JvmStatic
    fun outside(screen: Screen) {
        loading = screen
        val mc = Minecraft.getInstance()
        // It is never shown, but mods expect it to be complete.
        //? if >=1.21.11 {
        /*screen.init(mc.window.guiScaledWidth, mc.window.guiScaledHeight)
        *///?} else
        screen.init(mc, mc.window.guiScaledWidth, mc.window.guiScaledHeight)
        outside()
    }

    @JvmStatic
    fun outside() {
        val mc = Minecraft.getInstance()
        open = mc.currentScreen
        setScreen(mc, loading)
    }

    @JvmStatic
    fun inside() {
        val mc = Minecraft.getInstance()
        // Something may have opened one in between.
        if (mc.currentScreen === loading) setScreen(mc, open)
        open = null
    }

    private fun setScreen(mc: Minecraft, screen: Screen?) {
        //? if >=26.2 {
        /*(mc.gui as dev.permalan.mixin.MinecraftScreenAccessor).`permalan$screen`(screen)
        *///?} else
        (mc as dev.permalan.mixin.MinecraftScreenAccessor).`permalan$screen`(screen)
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        // The old host is gone before its time. Nothing is lost, the new world is about to open.
        if (on && mc.level == null && mc.currentScreen is DisconnectedScreen) {
            mc.show(MessageScreen(Component.translatable("permalan.handoff.opening")))
        }
    }

    /** The server is ready: the client leaves the old host for it. */
    @JvmStatic
    fun change(mc: Minecraft) {
        val game = mc as MinecraftLoopAccessor
        val server = game.`permalan$server`()
        val action = leave ?: return
        inside()
        val t0 = System.nanoTime()
        Curtain.before(mc, Component.translatable("permalan.handoff.opening")) {}
        while (Curtain.isWaiting && (System.nanoTime() - t0) / 1_000_000 < PICTURE_FRAMES_MILLIS) game.`permalan$runTick`(true)
        Curtain.again()
        // Mods ask whether the player leaves a world of their own: then they keep what the new server uses already.
        on = false
        game.`permalan$local`(true)
        dev.permalan.compat.KeptJei.leaving()
        Between.leaving(mc)
        // Leaving a world of one's own stops its server.
        stash = server
        try {
            mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.opening")))
        } finally {
            stash = null
            game.`permalan$server`(server)
            game.`permalan$local`(true)
        }
        action()
        //? if <1.21.9 {
        val services = net.minecraft.server.Services.create((mc as dev.permalan.mixin.MinecraftAuthAccessor).`permalan$authentication`(), mc.gameDirectory)
        services.profileCache().setExecutor(mc)
        net.minecraft.world.level.block.entity.SkullBlockEntity.setup(services, mc)
        //?}
        loading?.let { mc.show(it) }
        PermaLan.LOG.info("Handoff: left the previous host in {} ms", (System.nanoTime() - t0) / 1_000_000)
    }

    private var stash: net.minecraft.client.server.IntegratedServer? = null

    /** Whether the server that runs is not the one of the world that is being left. */
    @JvmStatic
    val keepsServer: Boolean get() = on || stash != null
}
