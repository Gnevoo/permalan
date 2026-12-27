// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
@file:JvmName("Compat")

package dev.permalan.compat

//? if <1.18
/*import dev.hopline.compat.chatMessage*/
import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

// Screens and widgets that draw themselves. Before 1.20 the ones in the legacy package add the newer drawing methods.
//? if >=1.20 {
typealias PlainScreen = Screen
typealias DrawnWidget = net.minecraft.client.gui.components.AbstractWidget
//?} else {
/*typealias PlainScreen = dev.permalan.compat.legacy.PlainScreen
typealias DrawnWidget = dev.permalan.compat.legacy.DrawnWidget
*///?}

//? if >=1.21.9 && <1.21.11 {
/*/^* GuiGraphics.renderOutline, which is missing in these versions (see stonecutter.gradle.kts). ^/
fun outline(g: net.minecraft.client.gui.GuiGraphics, x: Int, y: Int, width: Int, height: Int, color: Int) {
    g.fill(x, y, x + width, y + 1, color)
    g.fill(x, y + height - 1, x + width, y + height, color)
    g.fill(x, y + 1, x + 1, y + height - 1, color)
    g.fill(x + width - 1, y + 1, x + width, y + height - 1, color)
}
*///?}

/** Java-friendly entry point for PermaLAN's mixins: opens [screen] through Hopline's version-safe helper. */
fun showScreen(mc: Minecraft, screen: Screen?) {
    mc.show(screen)
}

//? if <1.18 {
/*/^* The same for a line only this player sees. ^/
fun showInChat(mc: Minecraft, text: net.minecraft.network.chat.Component) {
    mc.chatMessage(text)
}
*///?}
