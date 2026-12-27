// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import com.mojang.blaze3d.vertex.PoseStack
import dev.hopline.compat.legacy.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/** Vanilla's screen with the drawing methods it has from Minecraft 1.20 on. */
abstract class PlainScreen(title: Component) : Screen(title) {
    final override fun render(poseStack: PoseStack, mouseX: Int, mouseY: Int, partialTick: Float) =
        render(GuiGraphics(poseStack), mouseX, mouseY, partialTick)

    open fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) =
        super.render(guiGraphics.pose(), mouseX, mouseY, partialTick)

    open fun renderBackground(guiGraphics: GuiGraphics) = super.renderBackground(guiGraphics.pose())

    //? if <1.17 {
    /*protected fun <T : net.minecraft.client.gui.components.AbstractWidget> addRenderableWidget(widget: T): T = addButton(widget)

    protected fun clearWidgets() {
        buttons.clear()
        children.clear()
    }
    *///?}

    //? if <1.19 {
    /*protected fun rebuildWidgets() {
        clearWidgets()
        focused = null
        init()
    }
    *///?}
}
