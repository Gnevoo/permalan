// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.ellipsize
import dev.hopline.client.ui.wrapLines
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

enum class Difficulty(val key: String, val color: Int) {
    EASY("permalan.setup.difficulty.easy", HoplineUi.SUCCESS),
    MEDIUM("permalan.setup.difficulty.medium", 0xFFFFDD55.toInt()),
    HARD("permalan.setup.difficulty.hard", HoplineScreen.ERROR),
}

/**
 * False when the mouse is outside [band]: a card partly scrolled out of its list is drawn clipped, and a
 * press on the hidden part must not open it. Keyboard presses with the mouse elsewhere are rare here.
 */
internal fun pressAllowed(band: IntRange?): Boolean {
    if (band == null) return true
    val mc = Minecraft.getInstance()
    val screenH = mc.window.screenHeight
    if (screenH <= 0) return true
    //? if >=26.4 {
    /*val y = dev.hopline.compat.guiMouseY().toDouble()
    *///?} else
    val y = mc.mouseHandler.ypos() * mc.window.guiScaledHeight / screenH
    return y.toInt() in band
}

class ProviderCard(
    x: Int,
    y: Int,
    width: Int,
    private val title: Component,
    private val difficulty: Difficulty,
    private val timeText: Component,
    private val pros: Component,
    private val cons: Component,
    private val onClick: () -> Unit,
) : AbstractButton(x, y, width, layoutHeight(width, title, difficulty, timeText, pros, cons), title) {

    companion object {
        private const val PAD_X = 6
        private const val HEADER_GAP = 4
        private const val TITLE_Y = 5
        private const val SECONDARY_Y = 16
        private const val GAP_BELOW_ONE_LINE_HEADER = 6
        private const val GAP_BELOW_TWO_LINE_HEADER = 2
        private const val LINE_SPACING = 2
        private const val BOTTOM_PAD = 4

        /**
         * Height the card needs at [width]: the header is one line, or two when the secondary label does not fit
         * beside the title, and the pros and the cons each wrap on their own lines below it.
         */
        fun layoutHeight(
            width: Int,
            title: Component,
            difficulty: Difficulty,
            timeText: Component,
            pros: Component,
            cons: Component,
        ): Int {
            val font = Minecraft.getInstance().font
            val maxTextWidth = textWidth(width)
            val bodyLines = font.wrapLines(pros, maxTextWidth).size + font.wrapLines(cons, maxTextWidth).size
            return headerHeight(font, width, title, difficulty, timeText) + bodyLines * lineStep(font) + BOTTOM_PAD
        }

        private fun textWidth(width: Int): Int = (width - 2 * PAD_X).coerceAtLeast(1)

        private fun lineStep(font: Font): Int = font.lineHeight + LINE_SPACING

        /** Y offset from the top of the card where the pros/cons block starts. */
        private fun headerHeight(font: Font, width: Int, title: Component, difficulty: Difficulty, timeText: Component): Int =
            if (headerFits(font, width, title, difficulty, timeText)) {
                TITLE_Y + font.lineHeight + GAP_BELOW_ONE_LINE_HEADER
            } else {
                SECONDARY_Y + font.lineHeight + GAP_BELOW_TWO_LINE_HEADER
            }

        private fun secondaryWidth(font: Font, difficulty: Difficulty, timeText: Component): Int =
            font.width(timeWithSep(timeText)) + font.width(Component.translatable(difficulty.key))

        private fun headerFits(
            font: Font,
            width: Int,
            title: Component,
            difficulty: Difficulty,
            timeText: Component,
        ): Boolean = font.width(title) <= width - 2 * PAD_X - secondaryWidth(font, difficulty, timeText) - HEADER_GAP

        private fun timeWithSep(timeText: Component): Component = Component.empty().append(timeText).append(" · ")
    }

    private val maxTextWidth: Int = textWidth(width)
    private val wrappedPros: List<FormattedCharSequence> = Minecraft.getInstance().font.wrapLines(pros, maxTextWidth)
    private val wrappedCons: List<FormattedCharSequence> = Minecraft.getInstance().font.wrapLines(cons, maxTextWidth)

    /** Rows of the scrolling list where a press counts; the rest of the card is scrolled out of view. */
    var clickBand: IntRange? = null

    //? if >=1.21.9 {
    /*override fun onPress(input: net.minecraft.client.input.InputWithModifiers) {
        if (pressAllowed(clickBand)) onClick()
    }
    *///?} else {
    override fun onPress() {
        if (pressAllowed(clickBand)) onClick()
    }
    //?}

    //? if >=1.21.11 {
    /*override fun renderContents(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) { drawCard(g, mouseX, mouseY) }
    *///?} else {
    override fun renderWidget(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) { drawCard(g, mouseX, mouseY) }
    //?}

    override fun updateWidgetNarration(output: NarrationElementOutput) {
        defaultButtonNarrationText(output)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun drawCard(g: GuiGraphics, mouseX: Int, mouseY: Int) {
        val bgColor = if (active) {
            if (isHovered() || isFocused()) 0xC0303A48.toInt() else 0xA0101418.toInt()
        } else {
            0x80101010.toInt()
        }
        g.fill(x, y, x + width, y + height, bgColor)

        val outlineColor = if (!active) {
            0xFF303030.toInt()
        } else if (isHovered() || isFocused()) {
            HoplineScreen.TEXT
        } else {
            0xFF505860.toInt()
        }
        g.renderOutline(x, y, width, height, outlineColor)

        val font = Minecraft.getInstance().font
        val titleColor = if (active) HoplineScreen.TEXT else HoplineUi.GRAY
        val diffComp = Component.translatable(difficulty.key)
        val timeWithSep = timeWithSep(timeText)
        val timeColor = if (active) HoplineScreen.MUTED else 0xFF707070.toInt()
        val diffWidth = font.width(diffComp)
        val timeWidth = font.width(timeWithSep)

        val prosColor = if (active) 0xFF7FD97F.toInt() else 0xFF707070.toInt()
        val consColor = if (active) 0xFFE07070.toInt() else 0xFF707070.toInt()

        if (headerFits(font, width, title, difficulty, timeText)) {
            // Compact: title on the left, time and difficulty right-aligned on the same line.
            g.drawString(font, title, x + PAD_X, y + TITLE_Y, titleColor, true)
            val diffX = x + width - PAD_X - diffWidth
            g.drawString(font, diffComp, diffX, y + TITLE_Y, difficulty.color, true)
            g.drawString(font, timeWithSep, diffX - timeWidth, y + TITLE_Y, timeColor, true)
        } else {
            // Narrow: the title stays on its own line and the whole time/difficulty label
            // ("~4 min · Medium") moves to the next line as one unit, never split across lines.
            g.drawString(font, font.ellipsize(title.string, maxTextWidth), x + PAD_X, y + TITLE_Y, titleColor, true)
            if (timeWidth + diffWidth <= maxTextWidth) {
                g.drawString(font, timeWithSep, x + PAD_X, y + SECONDARY_Y, timeColor, true)
                g.drawString(font, diffComp, x + PAD_X + timeWidth, y + SECONDARY_Y, difficulty.color, true)
            } else {
                // Even the secondary label alone is wider than the card: ellipsize it whole.
                val whole = Component.empty().append(timeWithSep).append(diffComp)
                g.drawString(font, font.ellipsize(whole.string, maxTextWidth), x + PAD_X, y + SECONDARY_Y, timeColor, true)
            }
        }

        // Pros and cons each get their own wrapped lines below the header: they are never ellipsized.
        var textY = y + headerHeight(font, width, title, difficulty, timeText)
        textY = drawWrapped(g, font, wrappedPros, textY, prosColor)
        drawWrapped(g, font, wrappedCons, textY, consColor)
    }

    /** Draws [lines] from [startY], one under the other; returns the Y after the last line. */
    private fun drawWrapped(
        g: GuiGraphics,
        font: Font,
        lines: List<FormattedCharSequence>,
        startY: Int,
        color: Int,
    ): Int {
        var lineY = startY
        for (line in lines) {
            g.drawString(font, line, x + PAD_X, lineY, color, false)
            lineY += font.lineHeight + LINE_SPACING
        }
        return lineY
    }
}
