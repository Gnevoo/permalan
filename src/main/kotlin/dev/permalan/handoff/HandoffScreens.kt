// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.client.ui.CachedLabel
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.show
import dev.permalan.client.ActiveJoin
import dev.permalan.client.JoinFlow
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component

/** A title, one line that says what is happening and at most one button. */
abstract class HandoffProgressScreen(title: Component) : HoplineScreen(title) {
    private val label = CachedLabel()

    protected abstract fun status(): Component

    override fun shouldCloseOnEsc(): Boolean = false

    protected fun addButton(text: Component, onPress: (Button) -> Unit): Button = addRenderableWidget(
        Button.builder(text) { onPress(it) }
            .bounds(width / 2 - BUTTON_WIDTH / 2, height / 2 + 18, BUTTON_WIDTH, HoplineUi.BUTTON_HEIGHT).build(),
    )

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, maxOf(20, height / 2 - 46), TEXT)
        val text = status()
        label.get(text, TEXT, TEXT_WIDTH) { MultiLineLabel.create(font, colored(text, TEXT), TEXT_WIDTH) }
            .drawCentered(guiGraphics, width / 2, height / 2 - 18, font.lineHeight + 2)
    }

    private companion object {
        const val BUTTON_WIDTH = 200
        const val TEXT_WIDTH = 310
    }
}

/** For the host that leaves, while the game is passed on. */
class HandoffLeaveScreen(private val leaving: HandoffHost.Leaving) :
    HandoffProgressScreen(Component.translatable("permalan.handoff.passing", leaving.name)) {
    private var button: Button? = null

    override fun init() {
        button = addButton(Component.translatable("permalan.handoff.use_cloud")) {
            leaving.cancelled = true
            it.active = false
        }
    }

    override fun tick() {
        button?.active = leaving.cancellable && !leaving.cancelled
    }

    override fun status(): Component = Component.translatable(
        when (leaving.stage) {
            HandoffHost.Stage.PREPARING -> "permalan.handoff.passing.preparing"
            HandoffHost.Stage.ROUTES -> "permalan.handoff.passing.routes"
            HandoffHost.Stage.PASSING -> "permalan.handoff.passing.last"
            HandoffHost.Stage.DONE -> "permalan.handoff.passing.done"
            HandoffHost.Stage.FAILED -> "permalan.handoff.passing.failed"
        },
        leaving.name,
    )
}

/** For the other players, between the two hosts. */
class FastRejoinScreen(private val move: FastRejoin.Move) :
    HandoffProgressScreen(Component.translatable("permalan.handoff.moving", move.next.holder.name)) {
    private var button: Button? = null

    override fun init() {
        button = addButton(Component.translatable("permalan.handoff.no")) {
            FastRejoin.cancel()
            JoinFlow.closeActiveP2p()
            ActiveJoin.clear()
            Minecraft.getInstance().show(TitleScreen())
        }
    }

    /** Nobody presses what they do not see. */
    override fun tick() {
        button?.active = !Curtain.isUp
    }

    override fun status(): Component = Component.translatable("permalan.handoff.moving.status")
}
