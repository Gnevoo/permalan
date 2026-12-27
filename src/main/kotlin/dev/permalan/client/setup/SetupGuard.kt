// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.compat.currentScreen
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * Base for the setup wizard screens. A LAN world keeps ticking while a screen is open, so the
 * host player could die behind the wizard; while any wizard screen is shown the player is made
 * invulnerable, and the previous state is restored once the wizard is left.
 */
abstract class WizardScreen(title: Component) : HoplineScreen(title) {
    //? if >=1.20 {
    override fun added() {
        super.added()
        SetupGuard.engage()
    }
    //?} else {
    /*// Older screens are not told when they are shown: the first frame does it.
    override fun render(guiGraphics: dev.hopline.compat.legacy.GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        SetupGuard.engage()
        super.render(guiGraphics, mouseX, mouseY, partialTick)
    }
    *///?}

    override fun removed() {
        super.removed()
        val mc = Minecraft.getInstance()
        // the next screen is set after removed(); check on the next task
        mc.execute { if (mc.currentScreen !is WizardScreen) SetupGuard.release() }
    }
}

object SetupGuard {
    private var engaged = false
    private var previousInvulnerable = false

    fun engage() {
        if (engaged) return
        engaged = true
        apply(true)
    }

    fun release() {
        if (!engaged) return
        engaged = false
        apply(false)
    }

    private fun apply(on: Boolean) {
        val mc = Minecraft.getInstance()
        val server = mc.singleplayerServer ?: return
        val uuid = mc.player?.uuid ?: return
        server.execute {
            val player = server.playerList.getPlayer(uuid) ?: return@execute
            if (on) {
                previousInvulnerable = player.abilities.invulnerable
                player.abilities.invulnerable = true
            } else {
                player.abilities.invulnerable = previousInvulnerable
            }
            player.onUpdateAbilities()
            PermaLan.LOG.debug("Setup guard {}", if (on) "on" else "off")
        }
    }
}
