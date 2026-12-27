// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.drawLeft
import dev.hopline.compat.tooltip
import dev.hopline.compat.blitTexture
import dev.permalan.compat.InputCodes
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class WizardImage(
    val texture: ResourceLocation,
    val width: Int,
    val height: Int,
    val captionKey: String,
)

class WizardStep(
    val titleKey: String,
    val bodyKey: String,
    val actions: List<Pair<String, () -> Unit>> = emptyList(),
    val note: Component? = null,
    val images: List<WizardImage> = emptyList(),
)

private data class WrappedLine(val text: String, val indent: Int)

abstract class StepWizardScreen(
    title: Component,
    protected val parent: Screen?,
) : WizardScreen(title) {

    companion object {
        const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val CONTENT_MAX_WIDTH = 480
        private const val SCREEN_SIDE_MARGIN = 20
        private const val NAV_BUTTON_MAX_WIDTH = 120
        private const val STATUS_PAD = 12
        private const val MIN_IMAGE_AREA = 40
        private const val VIEW_BUTTON_WIDTH = 110
        private const val ARROW_SIZE = 20
        private const val IMAGE_BORDER_COLOR = HoplineUi.GRAY
        private const val IMAGE_HOVER_BORDER_COLOR = HoplineScreen.TEXT
        private const val CAPTION_COLOR = HoplineUi.CAPTION
        private const val HEADER_Y = 10
        private const val TITLE_Y = 28
        private const val PANEL_MARGIN = 8
        private const val PANEL_PADDING = 10
        private const val NAV_BOTTOM_OFFSET = 28
        private const val PANEL_FILL_COLOR = 0xC0101418.toInt()
        private const val PANEL_BORDER_COLOR = HoplineUi.PANEL_BORDER
        private val SIDE_FRACTIONS = doubleArrayOf(0.5, 0.58, 0.66)
        private const val MIN_TEXT_COLUMN = 120
        private const val COLUMN_GAP = 12
        private const val STACKED_MIN_INNER_WIDTH = 300
        private const val TEXT_LINE_SPACING = 11
        private const val BUTTON_GAP = 4
        private const val ACTION_GAP = 8
        private const val TEXT_COLOR = HoplineScreen.TEXT
        private const val NOTE_COLOR = HoplineUi.WARN
        private val NUMBERED_PREFIX = Regex("^\\d+\\. ")
    }

    abstract val steps: List<WizardStep>

    protected var stepIndex = 0
    protected var status: Component? = null
    protected var statusColor = HoplineScreen.TEXT
    protected var warning: Component? = null
    protected var busy = false

    private var bodyLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var noteLabel: MultiLineLabel? = null
    private var noteY: Int = 0
    private var statusY: Int = 0

    private var imageIndex = 0
    private var imagesDrawn = false
    private var imageX = 0
    private var imageY = 0
    private var imageW = 0
    private var imageH = 0
    private var captionY = 0
    private var controlsY = 0

    // Single-image pages: pre-wrapped body/note lines drawn in a text column next to or above the image.
    private var singleImage = false
    private var wrappedBody: List<WrappedLine> = emptyList()
    private var wrappedNote: List<WrappedLine> = emptyList()
    private var wrappedX = 0
    private var wrappedY = 0
    private var wrappedNoteY = 0

    protected open fun buildFinalStep(top: Int, left: Int, width: Int): Int = top

    protected open fun onCancelBusy() {}

    // Shared content geometry: header, panel and Back/Next buttons all use the same left edge and width.
    private fun contentWidth(): Int = min(width - 2 * SCREEN_SIDE_MARGIN, CONTENT_MAX_WIDTH).coerceAtLeast(0)
    private fun contentLeft(): Int = (width - contentWidth()) / 2
    private fun panelTop(): Int = TITLE_Y + font.lineHeight + PANEL_MARGIN
    private fun panelBottom(): Int = height - NAV_BOTTOM_OFFSET - PANEL_MARGIN
    private fun innerLeft(): Int = contentLeft() + PANEL_PADDING
    private fun innerWidth(): Int = max(1, contentWidth() - 2 * PANEL_PADDING)
    private fun innerTop(): Int = panelTop() + 1 + PANEL_PADDING
    private fun innerBottom(): Int = panelBottom() - 1 - PANEL_PADDING

    //? if >=1.20.2 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
    //?} else {
    /*override fun renderBackground(guiGraphics: GuiGraphics) {
        super.renderBackground(guiGraphics)
    *///?}
        if (steps.isEmpty()) return
        val left = contentLeft()
        val right = left + contentWidth()
        val top = panelTop()
        val bottom = panelBottom()
        guiGraphics.fill(left - 1, top, right + 1, bottom, PANEL_BORDER_COLOR)
        guiGraphics.fill(left, top + 1, right, bottom - 1, PANEL_FILL_COLOR)
    }

    override fun init() {
        if (steps.isEmpty()) return
        stepIndex = stepIndex.coerceIn(0, steps.lastIndex)
        val step = steps[stepIndex]
        val images = step.images
        imageIndex = if (images.isEmpty()) 0 else imageIndex.coerceIn(0, images.lastIndex)
        val contentW = contentWidth()
        val left = contentLeft()
        val centerX = width / 2
        val lineHeight = font.lineHeight + 2
        val inLeft = innerLeft()
        val inW = innerWidth()
        val inTop = innerTop()
        val inBottom = innerBottom()
        val bottomY = height - NAV_BOTTOM_OFFSET

        bodyLabel = MultiLineLabel.EMPTY
        noteLabel = null
        singleImage = false
        wrappedBody = emptyList()
        wrappedNote = emptyList()
        imagesDrawn = false
        imageW = 0
        imageH = 0

        if (images.isEmpty()) {
            bodyLabel = MultiLineLabel.create(font, colored(Component.translatable(step.bodyKey), 0xFFE0E0E0.toInt()), inW)
            var y = inTop + bodyLabel.lineCount * lineHeight

            val note = step.note
            if (note != null) {
                val nl = MultiLineLabel.create(font, colored(note, HoplineUi.WARN), inW)
                noteLabel = nl
                noteY = y + 6
                y = noteY + nl.lineCount * lineHeight
            }

            if (step.actions.isNotEmpty()) {
                y = addActionRow(step, y + 8, inLeft, inW)
            }
            if (stepIndex == steps.lastIndex) {
                y += 8
                y = buildFinalStep(y, inLeft, inW)
            }
            statusY = y + 8
        } else if (images.size == 1) {
            val statusLine = inBottom - font.lineHeight
            statusY = statusLine
            layoutSingleImage(step, images[0], inLeft, inTop, inW, statusLine)
        } else {
            bodyLabel = MultiLineLabel.create(font, colored(Component.translatable(step.bodyKey), 0xFFE0E0E0.toInt()), inW)
            var y = inTop + bodyLabel.lineCount * lineHeight

            val note = step.note
            if (note != null) {
                val nl = MultiLineLabel.create(font, colored(note, HoplineUi.WARN), inW)
                noteLabel = nl
                noteY = y + 6
                y = noteY + nl.lineCount * lineHeight
            }

            statusY = inBottom - font.lineHeight
            var bottomCursor = statusY - 4
            if (step.actions.isNotEmpty()) {
                val actionY = bottomCursor - BUTTON_HEIGHT
                addActionRow(step, actionY, inLeft, inW)
                bottomCursor = actionY - 6
            }

            val areaTop = y + 6
            val avail = bottomCursor - areaTop
            val below = lineHeight + 4 + ARROW_SIZE
            val imageMaxH = avail - below - 4
            if (imageMaxH >= MIN_IMAGE_AREA) {
                imagesDrawn = true
                val img = images[imageIndex]
                val scale = min(min(inW.toDouble() / img.width, imageMaxH.toDouble() / img.height), 1.0)
                imageW = max(1, (img.width * scale).roundToInt())
                imageH = max(1, (img.height * scale).roundToInt())
                val blockH = imageH + 4 + below
                val blockTop = areaTop + max(0, (avail - blockH) / 2)
                imageX = centerX - imageW / 2
                imageY = blockTop
                captionY = imageY + imageH + 4
                controlsY = captionY + lineHeight + 4
                addRenderableWidget(
                    Button.builder(Component.literal("<")) { switchImage(-1) }
                        .bounds(centerX - 44, controlsY, ARROW_SIZE, ARROW_SIZE).build()
                )
                addRenderableWidget(
                    Button.builder(Component.literal(">")) { switchImage(1) }
                        .bounds(centerX + 24, controlsY, ARROW_SIZE, ARROW_SIZE).build()
                )
            } else {
                val viewBtnY = bottomCursor - BUTTON_HEIGHT
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.wizardimg.show")) {
                        openViewer(images)
                    }.bounds(centerX - VIEW_BUTTON_WIDTH / 2, viewBtnY, VIEW_BUTTON_WIDTH, BUTTON_HEIGHT).build()
                )
            }
        }

        val btnW = min(NAV_BUTTON_MAX_WIDTH, contentW / 3)
        val backBtn = Button.builder(Component.translatable("gui.back")) {
            if (stepIndex > 0) {
                goToStep(stepIndex - 1)
            } else {
                onClose()
            }
        }.bounds(left, bottomY, btnW, BUTTON_HEIGHT).build()
        backBtn.active = !busy
        addRenderableWidget(backBtn)

        if (busy) {
            addRenderableWidget(
                Button.builder(Component.translatable("gui.cancel")) {
                    onCancelBusy()
                }.bounds(centerX - btnW / 2, bottomY, btnW, BUTTON_HEIGHT).build()
            )
        }

        if (stepIndex < steps.lastIndex) {
            val nextBtn = Button.builder(Component.translatable("permalan.setup.next")) {
                goToStep(stepIndex + 1)
            }.bounds(left + contentW - btnW, bottomY, btnW, BUTTON_HEIGHT).build()
            nextBtn.active = !busy
            addRenderableWidget(nextBtn)
        }
    }

    /**
     * Layout for a page with exactly one image inside the panel. Tries the image beside the text
     * (several column splits) and the image below the text, and keeps whichever shows the image
     * biggest; the chosen block is centred in the panel so no empty column or band is left. Only if
     * the image would still be under 40 px does the page fall back to a "show screenshot" button.
     */
    private fun layoutSingleImage(step: WizardStep, img: WizardImage, inLeft: Int, inTop: Int, inW: Int, statusLine: Int) {
        singleImage = true
        val contentBottom = statusLine - 4
        val availH = max(0, contentBottom - inTop)
        val body = Component.translatable(step.bodyKey).string
        val noteText = step.note?.string
        val actionCount = step.actions.size

        fun textHeight(w: Int): Int {
            var h = wrapParagraphs(body, w).size * TEXT_LINE_SPACING
            if (noteText != null) h += 4 + wrapParagraphs(noteText, w).size * TEXT_LINE_SPACING
            if (actionCount > 0) h += ACTION_GAP + actionCount * BUTTON_HEIGHT + (actionCount - 1) * BUTTON_GAP
            return h
        }

        fun fit(maxW: Int, maxH: Int): Pair<Int, Int> {
            if (maxW <= 0 || maxH <= 0) return 0 to 0
            // Never upscale past the texture's own pixels (blurry); downscale freely.
            val scale = min(min(maxW.toDouble() / img.width, maxH.toDouble() / img.height), 1.0)
            return max(1, (img.width * scale).roundToInt()) to max(1, (img.height * scale).roundToInt())
        }

        fun placeText(x: Int, y: Int, w: Int): Int {
            wrappedX = x
            wrappedY = y
            wrappedBody = wrapParagraphs(body, w)
            var cursor = y + wrappedBody.size * TEXT_LINE_SPACING
            if (noteText != null) {
                wrappedNote = wrapParagraphs(noteText, w)
                wrappedNoteY = cursor + 4
                cursor = wrappedNoteY + wrappedNote.size * TEXT_LINE_SPACING
            }
            if (actionCount > 0) cursor = addActionColumn(step, cursor + ACTION_GAP, x, w)
            return cursor
        }

        // Candidate layouts: image width fraction for side-by-side, or 0.0 for "image below text".
        var bestFraction = -1.0
        var bestW = 0
        var bestH = 0
        if (inW >= STACKED_MIN_INNER_WIDTH) {
            for (fraction in SIDE_FRACTIONS) {
                val imageColW = (inW * fraction).toInt()
                val textW = inW - imageColW - COLUMN_GAP
                if (textW < MIN_TEXT_COLUMN || textHeight(textW) > availH) continue
                val (w, h) = fit(imageColW, availH)
                if (w.toLong() * h > bestW.toLong() * bestH) {
                    bestFraction = fraction; bestW = w; bestH = h
                }
            }
        }
        run {
            val (w, h) = fit(inW, availH - textHeight(inW) - ACTION_GAP)
            // Stacked must win clearly (10 %) so pages keep the side-by-side look when it is close.
            if (w.toLong() * h * 10 > bestW.toLong() * bestH * 11) {
                bestFraction = 0.0; bestW = w; bestH = h
            }
        }

        val drawable = bestW >= MIN_IMAGE_AREA && bestH >= MIN_IMAGE_AREA
        if (drawable && bestFraction > 0.0) {
            val imageColW = (inW * bestFraction).toInt()
            val textLeft = inLeft + imageColW + COLUMN_GAP
            val textW = inLeft + inW - textLeft
            imagesDrawn = true
            imageW = bestW
            imageH = bestH
            imageX = inLeft + (imageColW - bestW) / 2
            imageY = inTop + (availH - bestH) / 2
            placeText(textLeft, inTop + max(0, (availH - textHeight(textW)) / 2), textW)
        } else if (drawable) {
            val total = textHeight(inW) + ACTION_GAP + bestH
            val top = inTop + max(0, (availH - total) / 2)
            val textBottom = placeText(inLeft, top, inW)
            imagesDrawn = true
            imageW = bestW
            imageH = bestH
            imageX = inLeft + (inW - bestW) / 2
            imageY = textBottom + ACTION_GAP
        } else {
            val total = textHeight(inW) + ACTION_GAP + BUTTON_HEIGHT
            val top = inTop + max(0, (availH - total) / 2)
            val textBottom = placeText(inLeft, top, inW)
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.wizardimg.show")) {
                    openViewer(listOf(img))
                }.bounds(inLeft, textBottom + ACTION_GAP, inW, BUTTON_HEIGHT).build()
            )
        }
    }

    /** Word-wraps plain text to the given width; words wider than width are split. */
    private fun wrapPlain(text: String, width: Int): List<String> {
        val lines = mutableListOf<String>()
        if (text.isEmpty()) {
            lines.add("")
            return lines
        }
        val limit = max(1, width)
        var current = ""
        for (word in text.split(' ')) {
            var remaining = word
            while (true) {
                val candidate = if (current.isEmpty()) remaining else "$current $remaining"
                if (font.width(candidate) <= limit) {
                    current = candidate
                    break
                }
                if (current.isNotEmpty()) {
                    lines.add(current)
                    current = ""
                    continue
                }
                var take = 1
                while (take < remaining.length && font.width(remaining.substring(0, take + 1)) <= limit) take++
                lines.add(remaining.substring(0, take))
                remaining = remaining.substring(take)
                if (remaining.isEmpty()) break
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        return lines
    }

    /**
     * Wraps each '\n'-separated paragraph to the given width. Paragraphs starting with "N. " get a
     * hanging indent: wrapped continuation lines are shifted by the width of "N. ".
     */
    private fun wrapParagraphs(text: String, width: Int): List<WrappedLine> {
        val lines = mutableListOf<WrappedLine>()
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) {
                lines.add(WrappedLine("", 0))
                continue
            }
            val match = NUMBERED_PREFIX.find(paragraph)
            val indent = if (match != null) font.width(match.value) else 0
            if (indent > 0 && indent < width) {
                val wrapped = wrapPlain(paragraph, width)
                wrapped.forEachIndexed { index, line ->
                    if (index == 0) {
                        lines.add(WrappedLine(line, 0))
                    } else {
                        for (part in wrapPlain(line, width - indent)) {
                            lines.add(WrappedLine(part, indent))
                        }
                    }
                }
            } else {
                for (line in wrapPlain(paragraph, width)) {
                    lines.add(WrappedLine(line, 0))
                }
            }
        }
        return lines
    }

    private fun addActionRow(step: WizardStep, y: Int, left: Int, width: Int): Int {
        val count = step.actions.size
        val gap = 4
        val btnWidth = (width - (count - 1) * gap) / count
        step.actions.forEachIndexed { i, (labelKey, onPress) ->
            val bx = left + i * (btnWidth + gap)
            val bw = if (i == count - 1) left + width - bx else btnWidth
            val btn = Button.builder(Component.translatable(labelKey)) {
                onPress()
            }.bounds(bx, y, bw, BUTTON_HEIGHT).build()
            btn.active = !busy
            addRenderableWidget(btn)
        }
        return y + BUTTON_HEIGHT
    }

    /** Stacks action buttons vertically, each one as wide as the column. Returns the bottom y. */
    private fun addActionColumn(step: WizardStep, top: Int, left: Int, width: Int): Int {
        var y = top
        for ((labelKey, onPress) in step.actions) {
            val btn = Button.builder(Component.translatable(labelKey)) {
                onPress()
            }.bounds(left, y, width, BUTTON_HEIGHT).build()
            btn.active = !busy
            addRenderableWidget(btn)
            y += BUTTON_HEIGHT + BUTTON_GAP
        }
        return y - BUTTON_GAP
    }

    private fun switchImage(delta: Int) {
        val images = steps[stepIndex].images
        if (images.isEmpty()) return
        imageIndex = ((imageIndex + delta) % images.size + images.size) % images.size
        rebuildWidgets()
    }

    private fun openViewer(images: List<WizardImage>) {
        if (images.isEmpty()) return
        Minecraft.getInstance().show(WizardImageViewerScreen(this, images, imageIndex))
    }

    private fun goToStep(newIndex: Int) {
        stepIndex = newIndex.coerceIn(0, steps.lastIndex)
        imageIndex = 0
        status = null
        warning = null
        rebuildWidgets()
    }

    //? if >=1.21.9 {
    /*override fun mouseClicked(event: net.minecraft.client.input.MouseButtonEvent, doubleClick: Boolean): Boolean =
        onClick(event.x(), event.y(), event.button()) || super.mouseClicked(event, doubleClick)
    *///?} else {
    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean =
        onClick(mouseX, mouseY, button) || super.mouseClicked(mouseX, mouseY, button)
    //?}

    private fun onClick(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button == InputCodes.LEFT_BUTTON && imagesDrawn && imageW > 0 && imageH > 0 &&
            mouseX >= imageX && mouseX < imageX + imageW &&
            mouseY >= imageY && mouseY < imageY + imageH
        ) {
            openViewer(steps[stepIndex].images)
            return true
        }
        return false
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        if (steps.isEmpty()) return
        val step = steps[stepIndex]
        val centerX = width / 2
        val contentW = max(1, contentWidth())
        val left = contentLeft()
        val lineHeight = font.lineHeight + 2

        val header = Component.translatable("permalan.setup.step_of", stepIndex + 1, steps.size)
        guiGraphics.drawCenteredString(font, header, centerX, HEADER_Y, HoplineScreen.MUTED)

        val barY = HEADER_Y + font.lineHeight + 3
        guiGraphics.fill(left, barY, left + contentW, barY + 3, 0xFF404040.toInt())
        val filled = (contentW * (stepIndex + 1)) / steps.size
        if (filled > 0) {
            guiGraphics.fill(left, barY, left + filled, barY + 3, HoplineUi.SUCCESS)
        }

        guiGraphics.drawCenteredString(font, Component.translatable(step.titleKey), centerX, TITLE_Y, HoplineScreen.TEXT)

        if (singleImage) {
            var y = wrappedY
            for (line in wrappedBody) {
                guiGraphics.drawString(font, line.text, wrappedX + line.indent, y, TEXT_COLOR)
                y += TEXT_LINE_SPACING
            }
            var ny = wrappedNoteY
            for (line in wrappedNote) {
                guiGraphics.drawString(font, line.text, wrappedX + line.indent, ny, NOTE_COLOR)
                ny += TEXT_LINE_SPACING
            }
        } else {
            bodyLabel.drawLeft(guiGraphics, innerLeft(), innerTop(), lineHeight)
            noteLabel?.drawLeft(guiGraphics, innerLeft(), noteY, lineHeight)
        }

        if (imagesDrawn && step.images.isNotEmpty() && imageIndex < step.images.size) {
            val img = step.images[imageIndex]
            val hovered = mouseX >= imageX && mouseX < imageX + imageW && mouseY >= imageY && mouseY < imageY + imageH
            val border = if (hovered) IMAGE_HOVER_BORDER_COLOR else IMAGE_BORDER_COLOR
            guiGraphics.blitTexture(img.texture, imageX, imageY, 0f, 0f, imageW, imageH, img.width, img.height, img.width, img.height)
            guiGraphics.fill(imageX - 1, imageY - 1, imageX + imageW + 1, imageY, border)
            guiGraphics.fill(imageX - 1, imageY + imageH, imageX + imageW + 1, imageY + imageH + 1, border)
            guiGraphics.fill(imageX - 1, imageY, imageX, imageY + imageH, border)
            guiGraphics.fill(imageX + imageW, imageY, imageX + imageW + 1, imageY + imageH, border)
            if (step.images.size > 1) {
                guiGraphics.drawCenteredString(font, Component.translatable(img.captionKey), centerX, captionY, CAPTION_COLOR)
                val counter = Component.translatable("permalan.wizardimg.counter", imageIndex + 1, step.images.size)
                guiGraphics.drawCenteredString(font, counter, centerX, controlsY + 5, CAPTION_COLOR)
            } else if (hovered) {
                guiGraphics.tooltip(font, Component.translatable("permalan.wizardimg.zoom"), mouseX, mouseY)
            }
        }

        val st = status
        var nextY = statusY
        if (st != null) {
            val label = MultiLineLabel.create(font, colored(st, statusColor), max(1, contentW - 2 * STATUS_PAD))
            label.drawCentered(guiGraphics, centerX, statusY, lineHeight)
            nextY = statusY + label.lineCount * lineHeight
        }
        val warn = warning
        if (warn != null) {
            MultiLineLabel.create(font, colored(warn, HoplineUi.ORANGE), max(1, contentW - 2 * STATUS_PAD))
                .drawCentered(guiGraphics, centerX, nextY + 4, lineHeight)
        }
    }

    override fun onClose() {
        if (busy) {
            onCancelBusy()
        }
        Minecraft.getInstance().show(parent)
    }
}
