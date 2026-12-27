// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.permalan.compat.translationKey
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * A plain-words hint on Minecraft's "Saving world" screen while the shutdown save of a hosted
 * permanent world is slow. On a slow disk vanilla's own stopServer() save took 84 s in the WSL test
 * and more than 8 min in the Xtroz98 log, with nothing on screen but "Saving world", and players
 * force-quit the game, which risks the world.
 *
 * While the client waits for the integrated server to stop it does not tick and does not draw the
 * HUD: it only renders the current screen. So the hint is drawn from Screen's render method
 * (ScreenRenderMixin), and only on a screen titled with vanilla's "Saving world" key.
 */
object SlowSaveHint {
    /** Seconds of shutdown save before the hint appears. */
    const val DELAY_SECONDS = 10L

    private const val SAVING_KEY = "menu.savingLevel"

    /** Monotonic start of the hosted world's stopServer(), or null when no shutdown is running. */
    @Volatile
    private var stoppingSinceNanos: Long? = null

    /** Called on the Server thread at the start of stopServer() of a hosted permanent world. */
    fun begin(nowNanos: Long = System.nanoTime()) {
        stoppingSinceNanos = nowNanos
    }

    /** Called when stopServer() has finished, and when a new integrated server is created. */
    fun end() {
        stoppingSinceNanos = null
    }

    /** Whole seconds the shutdown save has been running, or null while the hint must not show. */
    fun secondsToShow(nowNanos: Long = System.nanoTime()): Long? {
        val since = stoppingSinceNanos ?: return null
        val seconds = (nowNanos - since).coerceAtLeast(0L) / 1_000_000_000L
        return if (seconds >= DELAY_SECONDS) seconds else null
    }

    /** True for a screen titled with vanilla's "Saving world" translation key. */
    fun isSavingTitleKey(key: String?): Boolean = key == SAVING_KEY

    /** From Screen's render method, every frame of every screen: must stay cheap. */
    @JvmStatic
    fun draw(screen: Screen, guiGraphics: GuiGraphics) {
        val seconds = secondsToShow() ?: return
        //? if >=1.14 {
        if (!isSavingTitleKey(translationKey(screen.title))) return
        //?} else
        /*if (screen.javaClass != dev.hopline.compat.MessageScreen::class.java) return // it has no title*/
        val font = Minecraft.getInstance().font
        val hint = Component.translatable("permalan.saving_slow", seconds)
        val wrapWidth = (screen.width - 40).coerceAtMost(360).coerceAtLeast(80)
        val label = MultiLineLabel.create(font, colored(hint, HoplineUi.WARN), wrapWidth)
        // Below vanilla's title (a framed box at the centre since 1.20.5, text at y 70 on 1.20.1).
        label.drawCentered(guiGraphics, screen.width / 2, screen.height / 2 + 36, font.lineHeight + 2)
    }
}
