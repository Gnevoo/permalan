// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.wrapLines
import dev.permalan.config.CloudAccount
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import java.util.Locale

/**
 * Shared base for destructive permanent-world confirmations that show a scrollable bullet list and
 * require typing the world name before enabling the red confirm button.
 */
abstract class TypedConfirmScreen(
    title: Component,
    protected val parent: Screen,
    protected val cloudId: String,
    protected val worldName: String,
) : HoplineScreen(title) {

    protected abstract val warning: Boolean

    // Bumped on the client thread before every worker starts (and on cancel), so stale results are dropped.
    @Volatile
    protected var attempt: Int = 0

    // WARN state: kept across rebuildWidgets() (window resize).
    protected var editText: String = ""
    protected var confirmButton: Button? = null
    protected var warnLines: List<Pair<FormattedCharSequence, Int>> = emptyList()
    protected var warnLeft: Int = 0
    protected var warnPanelWidth: Int = 0
    protected var warnViewTop: Int = 0
    protected var warnViewBottom: Int = 0
    protected var warnMaxScroll: Int = 0
    protected var warnScroll: Int = 0
    protected var warnTypeLabelY: Int = 0

    protected val bottomButtonY: Int get() = height - 28

    //? if >=1.20.5 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (warning && warnMaxScroll > 0) {
            val next = (warnScroll - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, warnMaxScroll)
            if (next != warnScroll) {
                warnScroll = next
                return true
            }
            if (scrollY != 0.0) return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (warning && warnMaxScroll > 0) {
            val next = (warnScroll - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, warnMaxScroll)
            if (next != warnScroll) {
                warnScroll = next
                return true
            }
            if (scrollY != 0.0) return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollY)
    }
    *///?}

    protected fun fittedWidth(label: Component): Int =
        minOf(width - 24, maxOf(BUTTON_WIDTH, font.width(label.string) + 20))

    protected fun addCenteredButton(label: Component, y: Int, action: () -> Unit): Button {
        val w = fittedWidth(label)
        val button = Button.builder(label) { action() }
            .bounds(width / 2 - w / 2, y, w, BUTTON_HEIGHT).build()
        addRenderableWidget(button)
        return button
    }

    protected fun canConfirm(): Boolean = editText.trim().equals(worldName.trim(), ignoreCase = true)

    protected fun updateConfirm() {
        confirmButton?.active = canConfirm()
    }

    protected fun buildWarnPanel(
        bullets: List<Component>,
        confirmLabel: Component,
        toggle: Pair<() -> Component, () -> Unit>?,
        onConfirm: () -> Unit,
    ) {
        val centerX = width / 2
        val buttonY = bottomButtonY
        val editW = minOf(EDIT_BOX_WIDTH, width - 24)
        val editY = buttonY - EDIT_GAP - EDIT_BOX_HEIGHT
        val typeLabelY = editY - font.lineHeight - 2
        val toggleY = typeLabelY - 6 - BUTTON_HEIGHT

        // The bullets live above the controls; they scroll when the window is too short for all of them.
        val viewTop = BODY_Y
        val viewBottom = if (toggle != null) toggleY - 6 else typeLabelY - 6
        // Whole lines only, so no bullet is shown cut in half when the list scrolls.
        val viewH = ((viewBottom - viewTop) / LINE_STEP * LINE_STEP).coerceAtLeast(LINE_STEP)
        warnTypeLabelY = typeLabelY
        warnViewTop = viewTop
        warnViewBottom = viewTop + viewH

        val panelW = minOf(width - 32, MAX_WARN_WIDTH).coerceAtLeast(60)
        warnPanelWidth = panelW
        warnLeft = (width - panelW) / 2
        val lines = ArrayList<Pair<FormattedCharSequence, Int>>()
        for (line in font.wrapLines(Component.translatable("permalan.stop.warn.header"), panelW)) {
            lines.add(line to 0)
        }
        for (bullet in bullets) {
            val wrapped = font.wrapLines(
                Component.literal("• ").append(bullet),
                (panelW - BULLET_INDENT).coerceAtLeast(20),
            )
            wrapped.forEachIndexed { index, line ->
                lines.add(line to if (index == 0) 0 else BULLET_INDENT)
            }
        }
        warnLines = lines
        warnMaxScroll = maxOf(0, lines.size * LINE_STEP - viewH)
        warnScroll = warnScroll.coerceIn(0, warnMaxScroll)

        if (toggle != null) {
            val (toggleLabel, onToggle) = toggle
            val toggleW = fittedWidth(toggleLabel())
            val toggleButton = Button.builder(toggleLabel()) { pressed ->
                onToggle()
                pressed.message = toggleLabel()
            }.bounds(centerX - toggleW / 2, toggleY, toggleW, BUTTON_HEIGHT).build()
            addRenderableWidget(toggleButton)
        }

        val edit = EditBox(
            font,
            centerX - editW / 2,
            editY,
            editW,
            EDIT_BOX_HEIGHT,
            Component.translatable("permalan.stop.type_name"),
        )
        edit.setMaxLength(maxOf(48, worldName.length + 16))
        edit.value = editText
        edit.setResponder { text ->
            editText = text
            updateConfirm()
        }
        addRenderableWidget(edit)

        val halfW = minOf(BUTTON_WIDTH, (width - 24 - GAP) / 2)
        val totalW = 2 * halfW + GAP
        val leftX = centerX - totalW / 2
        val cancel = Button.builder(Component.translatable("gui.cancel")) {
            onClose()
        }.bounds(leftX, buttonY, halfW, BUTTON_HEIGHT).build()
        val confirm = Button.builder(
            confirmLabel.copy().withStyle(ChatFormatting.RED),
        ) {
            onConfirm()
        }.bounds(leftX + halfW + GAP, buttonY, halfW, BUTTON_HEIGHT).build()
        confirm.active = canConfirm()
        confirmButton = confirm
        addRenderableWidget(cancel)
        addRenderableWidget(confirm)
        setInitialFocus(cancel)
    }

    protected fun drawCenteredLines(
        guiGraphics: GuiGraphics,
        lines: List<FormattedCharSequence>,
        centerX: Int,
        top: Int,
        color: Int,
    ) {
        lines.forEachIndexed { index, line ->
            guiGraphics.drawString(font, line, centerX - font.width(line) / 2, top + index * LINE_STEP, color)
        }
    }

    protected fun renderWarn(guiGraphics: GuiGraphics) {
        val viewH = (warnViewBottom - warnViewTop).coerceAtLeast(LINE_STEP)
        if (warnLines.isNotEmpty()) {
            guiGraphics.enableScissor(warnLeft, warnViewTop, warnLeft + warnPanelWidth, warnViewBottom)
            var y = warnViewTop - warnScroll
            for ((line, offset) in warnLines) {
                if (y + font.lineHeight > warnViewTop && y < warnViewBottom) {
                    guiGraphics.drawString(font, line, warnLeft + offset, y, HoplineScreen.TEXT)
                }
                y += LINE_STEP
            }
            guiGraphics.disableScissor()
        }
        if (warnMaxScroll > 0) {
            val trackX = minOf(warnLeft + warnPanelWidth + 4, width - 6)
            guiGraphics.fill(trackX, warnViewTop, trackX + 4, warnViewBottom, 0x60000000)
            val thumbH = maxOf(12, viewH * viewH / (viewH + warnMaxScroll)).coerceAtMost(viewH)
            val thumbY = warnViewTop + (viewH - thumbH) * warnScroll / warnMaxScroll
            guiGraphics.fill(trackX, thumbY, trackX + 4, thumbY + thumbH, 0xFFC0C0C0.toInt())
        }
        guiGraphics.drawCenteredString(
            font,
            Component.translatable("permalan.stop.type_name"),
            width / 2,
            warnTypeLabelY,
            COLOR_MUTED,
        )
    }

    protected fun providerName(account: CloudAccount?): String = when (account?.provider) {
        "gdrive", "gscript", "gboxes" -> "Google Drive"
        "dropbox" -> "Dropbox"
        "s3" -> "S3"
        else -> account?.label ?: ""
    }

    protected fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / 1_000_000.0)

    protected fun describe(e: Exception): String = e.javaClass.simpleName + (e.message?.let { ": " + it.take(80) } ?: "")

    protected companion object {
        const val BUTTON_WIDTH = 200
        const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        const val GAP = 4
        const val TITLE_Y = 16
        const val BODY_Y = 40
        const val LINE_STEP = 10
        const val BULLET_INDENT = 10
        const val MAX_TEXT_WIDTH = 420
        const val MAX_WARN_WIDTH = 420
        const val EDIT_BOX_WIDTH = 200
        const val EDIT_BOX_HEIGHT = 20
        const val EDIT_GAP = 6
        const val SCROLL_STEP = 24.0
        const val COLOR_MUTED = HoplineScreen.MUTED
    }
}
