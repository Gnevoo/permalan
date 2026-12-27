// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.currentScreen
import dev.hopline.compat.drawCentered
import dev.hopline.compat.show
import dev.permalan.PermaLan
import java.util.UUID
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundSource

/**
 * The host that leaves is at the title screen at once: it is drawn over the world, which goes on until the next host
 * has it. Who closes the game sees the window go, and the game ends by itself when it is done. Client thread.
 *
 * The world stays the client's until then because many mods ask it for the server of the world.
 */
object QuietExit {
    private val worldSounds = SoundSource.values().filter { it != SoundSource.MASTER && it != SoundSource.MUSIC && it.name != "UI" }

    /** What is shown as title screen: some mods put their own in its place. */
    private var home: Screen? = null

    /** What the player opened meanwhile. It may start another world, so it has to wait. */
    private var wanted: Screen? = null
    private var hidden = false

    /** The player that is on the way out. */
    @Volatile
    private var player: UUID? = null

    /** Server thread. Nobody is at the keyboard any more. */
    @JvmStatic
    fun protects(id: UUID): Boolean = player == id

    fun begin(mc: Minecraft, quit: Boolean) {
        player = mc.player?.uuid
        wanted = null
        mc.soundManager.stop()
        goHome(mc)
        if (quit) hide(mc)
    }

    fun tick(mc: Minecraft) {
        val leaving = HandoffHost.leaving ?: return
        for (source in worldSounds) mc.soundManager.stop(null, source)
        when (val screen = mc.currentScreen) {
            home, is HandoffLeaveScreen -> {}
            // The world still speaks to this client: a chest, a death, a respawn.
            null, is AbstractContainerScreen<*>, is net.minecraft.client.gui.screens.DeathScreen -> goHome(mc)
            is TitleScreen -> {
                home = screen
                wanted = null
            }
            else -> {
                wanted = screen
                mc.show(HandoffLeaveScreen(leaving))
            }
        }
    }

    private fun goHome(mc: Minecraft) {
        mc.show(TitleScreen())
        home = mc.currentScreen
    }

    /** The screen to leave the world with. */
    fun end(): Screen = (wanted ?: home ?: TitleScreen()).also {
        player = null
        home = null
        wanted = null
    }

    fun hide(mc: Minecraft) {
        if (hidden) return
        hidden = true
        PermaLan.LOG.info("Handoff: the game closes once the world is passed on")
        try {
            setVisible(mc, false)
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Handoff: could not hide the window", e)
        }
    }

    /** There is something to see again. */
    fun unhide(mc: Minecraft) {
        if (!hidden) return
        hidden = false
        try {
            setVisible(mc, true)
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Handoff: could not show the window", e)
        }
    }

    /** A window in full screen cannot be hidden, only minimized. */
    private fun setVisible(mc: Minecraft, visible: Boolean) {
        //? if >=26.3 {
        /*val full = mc.options.fullscreen().get()
        *///?} else
        val full = mc.window.isFullscreen
        //? if >=26.3 {
        /*val window = mc.window.handle()
        when {
            visible -> if (full) org.lwjgl.sdl.SDLVideo.SDL_RestoreWindow(window) else org.lwjgl.sdl.SDLVideo.SDL_ShowWindow(window)
            full -> org.lwjgl.sdl.SDLVideo.SDL_MinimizeWindow(window)
            else -> org.lwjgl.sdl.SDLVideo.SDL_HideWindow(window)
        }
        *///?} else {
        //? if >=1.21.9 {
        /*val window = mc.window.handle()
        *///?} else
        val window = mc.window.window
        when {
            visible -> if (full) org.lwjgl.glfw.GLFW.glfwRestoreWindow(window) else org.lwjgl.glfw.GLFW.glfwShowWindow(window)
            full -> org.lwjgl.glfw.GLFW.glfwIconifyWindow(window)
            else -> org.lwjgl.glfw.GLFW.glfwHideWindow(window)
        }
        //?}
    }

    /** From Screen's render method, every frame of every screen. */
    @JvmStatic
    fun draw(screen: Screen, guiGraphics: GuiGraphics) {
        if (screen !== home) return
        val leaving = HandoffHost.leaving ?: return
        val font = Minecraft.getInstance().font
        val text = Component.translatable("permalan.handoff.passing.background", leaving.name)
        val label = MultiLineLabel.create(font, text, (screen.width - 40).coerceIn(80, 360))
        val line = font.lineHeight + 2
        val half = minOf(font.width(text), (screen.width - 40).coerceIn(80, 360)) / 2 + 6
        guiGraphics.fill(screen.width / 2 - half, 0, screen.width / 2 + half, label.lineCount * line + 6, 0xA0000000.toInt())
        label.drawCentered(guiGraphics, screen.width / 2, 4, line)
    }
}
