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
 * The next host goes on in the old world, which stands still, while its own server starts: with many mods that takes
 * several seconds. Minecraft opens a world in one go on the client thread, waiting for the server in a loop; meanwhile
 * that loop goes on with the game.
 *
 * The connection to the old host ends first, as always: mods keep settings of the host in one place for the whole
 * game, and drop them then, before the new server puts its own there. Only the world the player sees stays. To the
 * client the new server does not exist until the change, as it still is a guest. It also connects to the new server
 * behind the old world, which only goes when the new one is there to take its place. Client thread, except [isOn].
 *
 * The other players connect to the next host in the same way.
 */
object Seamless {
    private const val JOINING_MILLIS = 60_000L

    /** Fabric tells the mods on the thread of the network. */
    private const val TELL_MILLIS = 50L

    //? if forge {
    /*private const val FORGE = true
    *///?} else
    private const val FORGE = false

    /** Forge 1.20.1 has none of the means for it. */
    private val possible = !FORGE && System.getProperty("permalan.seamless", "true").toBoolean()

    fun fits(mc: Minecraft): Boolean = possible && mc.level != null && !mc.isLocalServer && dev.permalan.compat.HostIds.canStay

    @Volatile
    private var on = false

    /** The server of the new world is there, but the client is still a guest. */
    @JvmStatic
    val isOn: Boolean get() = on

    /** The server runs and this client is connecting to it, since then. */
    private var joiningSince = 0L

    /** What the new connection does is that of a player in a world of their own. */
    @Volatile
    private var ownWorld = false

    /** To the game, there is no server yet. */
    @JvmStatic
    val hidesServer: Boolean get() = on && !ownWorld

    /** This client goes to the server of somebody else. */
    @Volatile
    private var guest = false

    /** The server this client is going to is its own. Any thread. */
    @JvmStatic
    val opensOwn: Boolean get() = on && !guest

    private var loading: Screen? = null

    /** What the player has open meanwhile. */
    private var open: Screen? = null

    /** [open] opens the world; [leave] is done right after the connection to the old host has ended. */
    fun open(mc: Minecraft, leave: () -> Unit, open: () -> Unit) {
        if (!fits(mc)) {
            leaveNow(mc, leave)
            return open()
        }
        loading = null
        joiningSince = 0L
        ownWorld = false
        guest = false
        on = true
        longest = 0L
        tickedAt = System.nanoTime()
        try {
            hangUp(mc)
            leave()
            open()
            joiningSince = System.nanoTime()
            (mc as MinecraftLoopAccessor).`permalan$local`(false)
        } finally {
            if (loading != null) inside()
            if (joiningSince == 0L) on = false
        }
    }

    /** For the other players; [connect] opens the connection with the game's own screen. False if it is not possible. */
    fun join(mc: Minecraft, connect: () -> Unit): Boolean {
        if (!fits(mc)) return false
        loading = null
        joiningSince = 0L
        guest = true
        on = true
        longest = 0L
        tickedAt = System.nanoTime()
        try {
            hangUp(mc)
            connect()
            if (loading != null) joiningSince = System.nanoTime()
        } finally {
            if (joiningSince == 0L) on = false
        }
        return true
    }

    /** The screen of a connection that is being made. It works without being shown. */
    @JvmStatic
    fun connecting(screen: Screen) {
        loading = screen
    }

    private fun hangUp(mc: Minecraft) {
        dev.permalan.compat.KeptJei.leaving()
        // Not from which connection: NeoForge would forget the server's settings, and the old world still needs them.
        //? if neoforge {
        /*net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
            net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut(mc.gameMode, mc.player, null),
        )
        *///?}
        //? if >=1.21.9 {
        /*mc.level?.disconnect(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE)
        *///?} else
        mc.level?.disconnect()
        Thread.sleep(TELL_MILLIS)
    }

    /** The last one that could not do without its server. */
    private var broken: net.minecraft.world.entity.Entity? = null

    /** Client thread: a creature of the old world. */
    @JvmStatic
    fun <T : net.minecraft.world.entity.Entity> tickOld(tick: java.util.function.Consumer<T>, entity: T) {
        try {
            tick.accept(entity)
        } catch (t: Throwable) {
            if (broken?.type != entity.type) PermaLan.LOG.warn("Handoff: {} stands still in the old world", entity.type, t)
            broken = entity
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

    /** Until the new server has its settings, no mod can ask for them. */
    @JvmStatic
    fun mayTick(server: net.minecraft.client.server.IntegratedServer?): Boolean = server != null && server.getLevel(net.minecraft.world.level.Level.OVERWORLD) != null

    /** Between two frames: the packets of the new connection are handled next ([own]), or the old world goes on. */
    @JvmStatic
    fun frame(mc: Minecraft, own: Boolean) {
        if (!on || guest || joiningSince == 0L) return
        ownWorld = own
        (mc as MinecraftLoopAccessor).`permalan$local`(own)
    }

    /** The longest time without a tick meanwhile. */
    private var longest = 0L
    private var tickedAt = 0L

    private fun lived() {
        val now = System.nanoTime()
        longest = maxOf(longest, now - tickedAt)
        tickedAt = now
    }

    /** The player wants to close the game, which would forget about the new server. */
    private var closing = false

    /** The game is about to close. True if it has to wait: it does so as soon as the player is in the new world. */
    fun delaysClosing(): Boolean {
        if (on && !guest) closing = true
        return closing
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        if (closing && !on) {
            closing = false
            return mc.stop()
        }
        if (!on) return
        lived()
        if (joiningSince == 0L) return
        val going = if (guest) {
            // It says so with a screen when the connection fails.
            loading?.tick()
            mc.level != null && mc.currentScreen !is DisconnectedScreen
        } else {
            val connection = (mc as MinecraftLoopAccessor).`permalan$pending`()
            if (connection != null && mc.level != null) connection.tick()
            // For a moment it is neither: its channel says that it is open on a thread of its own.
            connection != null && (connection.isConnecting || connection.isConnected)
        }
        if (!on || going && (System.nanoTime() - joiningSince) / 1_000_000 < JOINING_MILLIS) return
        val reason = mc.currentScreen as? DisconnectedScreen
        if (guest) {
            on = false
            hangUpNew()
            (mc as MinecraftLoopAccessor).`permalan$pending`(null)
            if (mc.level == null && reason == null) return FastRejoin.cancel() // the player left by themselves
            PermaLan.LOG.warn("Handoff: the next host did not let this player in")
            Between.leaving(mc)
            if (mc.level != null) mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.opening")))
            mc.show(reason ?: DisconnectedScreen(net.minecraft.client.gui.screens.TitleScreen(), Component.translatable("connect.failed"), Component.translatable("disconnect.timeout")))
            return
        }
        PermaLan.LOG.error("Handoff: could not enter the world, although its server runs")
        change(mc)
        mc.leaveWorld(MessageScreen(Component.translatable("menu.savingLevel")))
        mc.show(reason ?: net.minecraft.client.gui.screens.TitleScreen())
    }

    private fun hangUpNew() {
        val screen = loading as? dev.permalan.mixin.ConnectScreenAccessor ?: return
        loading = null
        synchronized(screen) {
            screen.`permalan$aborted`(true)
            screen.`permalan$connection`()?.disconnect(Component.translatable("connect.aborted"))
        }
    }

    /** The new world comes with one of the next packets. */
    @JvmStatic
    fun almost(mc: Minecraft) {
        if (on && mc.isSameThread) Curtain.prepare(mc, Component.translatable("permalan.handoff.opening"))
    }

    /** The new world is here: the old one makes way. */
    @JvmStatic
    fun arrived(mc: Minecraft) {
        if (on && joiningSince != 0L && mc.isSameThread) change(mc)
    }

    private fun change(mc: Minecraft) {
        val game = mc as MinecraftLoopAccessor
        val server = game.`permalan$server`()
        lived()
        val t0 = System.nanoTime()
        if (mc.level != null) Curtain.raise(mc, Component.translatable("permalan.handoff.opening"))
        // Mods ask whether the player leaves a world of their own: then they keep what the new server uses already.
        on = false
        game.`permalan$local`(!guest)
        dev.permalan.compat.KeptJei.leaving()
        Between.leaving(mc)
        // Leaving a world of one's own stops its server.
        changing = true
        try {
            mc.leaveWorld(MessageScreen(Component.translatable("permalan.handoff.opening")))
        } finally {
            changing = false
            game.`permalan$server`(server)
            game.`permalan$local`(!guest)
        }
        //? if <1.21.9 {
        val services = net.minecraft.server.Services.create((mc as dev.permalan.mixin.MinecraftAuthAccessor).`permalan$authentication`(), mc.gameDirectory)
        services.profileCache().setExecutor(mc)
        net.minecraft.world.level.block.entity.SkullBlockEntity.setup(services, mc)
        //?}
        loading?.let { mc.show(it) }
        loading = null
        PermaLan.LOG.info("Handoff: in the new world after connecting for {} ms, the change took {} ms; longest pause in the old one {} ms", (System.nanoTime() - joiningSince) / 1_000_000, (System.nanoTime() - t0) / 1_000_000, longest / 1_000_000)
    }

    /** Whether the server that runs is not the one of the world that is being left. */
    @JvmStatic
    val keepsServer: Boolean get() = on || changing

    /**
     * The old world is being left, but its connection ended before: what waits to be done, and what mods have been
     * told since, belongs to the new world already.
     */
    @JvmStatic
    var changing = false
        private set
}
