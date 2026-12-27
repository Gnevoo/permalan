// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

import com.mojang.blaze3d.platform.NativeImage
import dev.hopline.compat.legacy.GuiGraphics
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
//? if >=1.17
import net.minecraft.client.gui.narration.NarratedElementType
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW

// Tabbed pages, which Minecraft has from 1.19.4 on.

class ScreenRectangle(private val x: Int, private val y: Int, val width: Int, val height: Int) {
    fun top(): Int = y
    fun left(): Int = x
}

/** Rows and columns of widgets; each column is as wide as its widest widget. */
class GridLayout {
    private class Cell(val widget: AbstractWidget, val row: Int, val column: Int, val span: Int)

    private val cells = ArrayList<Cell>()
    private var rowGap = 0
    private var columnGap = 0
    private var left = 0
    private var top = 0

    var width: Int = 0
        private set

    val widgets: List<AbstractWidget> get() = cells.map { it.widget }

    fun rowSpacing(gap: Int): GridLayout = apply { rowGap = gap }

    fun columnSpacing(gap: Int): GridLayout = apply { columnGap = gap }

    fun addChild(widget: AbstractWidget, row: Int, column: Int, @Suppress("UNUSED_PARAMETER") rows: Int, columns: Int) {
        cells.add(Cell(widget, row, column, columns))
    }

    fun setX(x: Int) = moveTo(x, top)

    fun setY(y: Int) = moveTo(left, y)

    private fun moveTo(x: Int, y: Int) {
        for (cell in cells) {
            cell.widget.x += x - left
            cell.widget.y += y - top
        }
        left = x
        top = y
    }

    fun arrangeElements() {
        val columns = IntArray(cells.maxOfOrNull { it.column + it.span } ?: 0)
        for (cell in cells.sortedBy { it.span }) {
            val covered = cell.column until cell.column + cell.span
            val missing = cell.widget.width - covered.sumOf { columns[it] } - (cell.span - 1) * columnGap
            if (missing <= 0) continue
            for (i in covered) columns[i] += missing / cell.span
            columns[covered.last] += missing % cell.span
        }
        val rows = IntArray(cells.maxOfOrNull { it.row + 1 } ?: 0)
        for (cell in cells) rows[cell.row] = maxOf(rows[cell.row], cell.widget.height)
        for (cell in cells) {
            cell.widget.x = left + (0 until cell.column).sumOf { columns[it] + columnGap }
            cell.widget.y = top + (0 until cell.row).sumOf { rows[it] + rowGap }
        }
        width = columns.sum() + (columns.size - 1).coerceAtLeast(0) * columnGap
    }
}

abstract class Tab(val tabTitle: Component) {
    abstract val widgets: List<AbstractWidget>
    abstract fun doLayout(rectangle: ScreenRectangle)
}

abstract class GridLayoutTab(title: Component) : Tab(title) {
    protected val layout = GridLayout()

    override val widgets: List<AbstractWidget> get() = layout.widgets
}

/** Shows the widgets of one tab at a time. */
class TabManager(private val add: (AbstractWidget) -> Unit, private val remove: (AbstractWidget) -> Unit) {
    private var area: ScreenRectangle? = null

    var currentTab: Tab? = null
        private set

    fun setTabArea(area: ScreenRectangle) {
        this.area = area
        currentTab?.doLayout(area)
    }

    fun setCurrentTab(tab: Tab, playSound: Boolean) {
        if (tab === currentTab) return
        currentTab?.widgets?.forEach(remove)
        currentTab = tab
        tab.widgets.forEach(add)
        area?.let(tab::doLayout)
        if (playSound) {
            Minecraft.getInstance().soundManager.play(
                net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0f),
            )
        }
    }
}

/** The strip of tab names at the top. Ctrl+Tab, Ctrl+1-9 and, when focused, the arrow keys change the tab. */
class TabNavigationBar(private val manager: TabManager, screenWidth: Int, private val tabs: List<Tab>) :
    DrawnWidget(0, 0, screenWidth, HEIGHT, Component.empty()) {

    private val tabWidth = minOf(MAX_WIDTH, screenWidth) / tabs.size.coerceAtLeast(1)
    private val tabsLeft = (screenWidth - tabWidth * tabs.size) / 2

    private fun tabAt(mouseX: Double): Int? =
        ((mouseX - tabsLeft) / tabWidth).let { if (it < 0 || it >= tabs.size) null else it.toInt() }

    override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val font = Minecraft.getInstance().font
        guiGraphics.fill(0, 0, width, HEIGHT, BAR)
        guiGraphics.fill(0, HEIGHT - 1, width, HEIGHT, LINE)
        val hovered = if (mouseY in 0 until HEIGHT) tabAt(mouseX.toDouble()) else null
        tabs.forEachIndexed { i, tab ->
            val left = tabsLeft + i * tabWidth
            val selected = tab === manager.currentTab
            guiGraphics.fill(left + 1, 2, left + tabWidth - 1, HEIGHT - 1, if (selected) SELECTED else if (i == hovered) HOVERED else NORMAL)
            val name = font.substrByWidth(tab.tabTitle, tabWidth - 6).string
            guiGraphics.drawCenteredString(font, name, left + tabWidth / 2, 8, if (selected || i == hovered) WHITE else GREY)
            if (selected) {
                val half = font.width(name) / 2 + 2
                guiGraphics.fill(left + tabWidth / 2 - half, HEIGHT - 4, left + tabWidth / 2 + half, HEIGHT - 3, if (isFocused) WHITE else GREY)
            }
        }
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0 || mouseY < 0 || mouseY >= HEIGHT) return false
        select(tabAt(mouseX) ?: return false)
        return true
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val step = when (keyCode) {
            GLFW.GLFW_KEY_LEFT -> -1
            GLFW.GLFW_KEY_RIGHT -> 1
            else -> return false
        }
        if (!isFocused) return false
        move(step)
        return true
    }

    fun keyPressed(keyCode: Int): Boolean {
        if (!Screen.hasControlDown()) return false
        when (keyCode) {
            GLFW.GLFW_KEY_TAB -> move(if (Screen.hasShiftDown()) -1 else 1)
            in GLFW.GLFW_KEY_1..GLFW.GLFW_KEY_9 -> select(keyCode - GLFW.GLFW_KEY_1)
            else -> return false
        }
        return true
    }

    private fun move(step: Int) = select(Math.floorMod(tabs.indexOf(manager.currentTab) + step, tabs.size))

    private fun select(index: Int) {
        tabs.getOrNull(index)?.let { manager.setCurrentTab(it, true) }
    }

    override fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput) {
        //? if >=1.17
        manager.currentTab?.let { narrationElementOutput.add(NarratedElementType.TITLE, it.tabTitle) }
    }

    private companion object {
        private const val HEIGHT = 24
        private const val MAX_WIDTH = 400
        private const val BAR = 0x90000000.toInt()
        private const val LINE = 0xFF606060.toInt()
        private const val NORMAL = 0xC0202020.toInt()
        private const val HOVERED = 0xC0383838.toInt()
        private const val SELECTED = 0xE0484848.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val GREY = 0xFFB0B0B0.toInt()
    }
}

fun buildTabBar(manager: TabManager, width: Int, tabs: List<Tab>, @Suppress("UNUSED_PARAMETER") titles: List<Component>): TabNavigationBar =
    TabNavigationBar(manager, width, tabs)

/** The icon of a server-list entry. */
class FaviconTexture private constructor(private val textures: TextureManager, private val location: ResourceLocation) {
    private var uploaded = false

    fun upload(image: NativeImage) {
        try {
            require(image.width == 64 && image.height == 64) { "Icon must be 64x64, but was ${image.width}x${image.height}" }
        } catch (e: IllegalArgumentException) {
            image.close()
            throw e
        }
        clear()
        textures.register(location, DynamicTexture(image))
        uploaded = true
    }

    fun clear() {
        if (uploaded) textures.release(location)
        uploaded = false
    }

    fun textureLocation(): ResourceLocation = if (uploaded) location else UNKNOWN

    fun close() = clear()

    companion object {
        private val UNKNOWN = ResourceLocation("textures/misc/unknown_server.png")

        fun forServer(textures: TextureManager, key: String): FaviconTexture =
            FaviconTexture(textures, ResourceLocation("permalan", "icons/$key"))
    }
}
