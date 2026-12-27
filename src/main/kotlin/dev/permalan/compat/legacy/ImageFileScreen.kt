// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat.legacy

//? if >=1.13 && <1.15 {
/*import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.scrollY
import dev.hopline.compat.show
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.io.File
import java.nio.file.Path

/^* Opens an image by going through the folders: these versions ship no library for the system's own dialog. ^/
class ImageFileScreen(
    private val parent: Screen?,
    title: Component,
    private val onChosen: (Path) -> Unit,
) : HoplineScreen(title) {

    /^* Null is the list of drives. ^/
    private var folder: File? = lastFolder
    private var files: List<File>? = null
    private var list: FileList? = null
    private var listTop = 0
    private var listBottom = 0

    override fun init() {
        listTop = 36
        listBottom = (height - 32).coerceAtLeast(listTop + ITEM_HEIGHT)
        val rows = FileList(COLUMN_WIDTH.coerceAtMost(width - 30))
        list = rows
        addRenderableWidget(rows)
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.settings.cancel")) { onClose() }
                .bounds(width / 2 - 75, height - 26, 150, HoplineUi.BUTTON_HEIGHT).build(),
        )
        if (files == null) open(folder) else refresh()
    }

    /^* Folders can be on a slow disk: read off the render thread. ^/
    private fun open(target: File?) {
        folder = target
        lastFolder = target
        files = null
        refresh()
        Thread({
            val found = try {
                if (target == null) File.listRoots().orEmpty().toList() else target.listFiles { file -> isShown(file) }.orEmpty().toList()
            } catch (e: SecurityException) {
                emptyList()
            }
            val sorted = found.map { it to it.isDirectory }
                .sortedWith(compareBy({ !it.second }, { it.first.name.lowercase() }))
                .map { it.first }
            Minecraft.getInstance().execute {
                if (folder != target) return@execute
                files = sorted
                refresh()
            }
        }, "PermaLAN-ImageFiles").apply { isDaemon = true }.start()
    }

    private fun isShown(file: File): Boolean =
        !file.isHidden && (file.isDirectory || file.extension.lowercase() in setOf("png", "jpg", "jpeg"))

    private fun refresh() {
        val here = folder
        val up = if (here == null) emptyList() else listOf(FileRow("..") { open(here.parentFile) })
        list?.replaceEntries(up + files.orEmpty().map { file -> row(file) })
        list?.scrollY = 0.0
    }

    private fun row(file: File): FileRow {
        // A drive has no name of its own
        val name = file.name.ifEmpty { file.path }
        if (folder == null || file.isDirectory) return FileRow(name.trimEnd('/', '\\') + "/") { open(file) }
        return FileRow(name) {
            Minecraft.getInstance().show(parent)
            onChosen(file.toPath())
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, 8, TEXT)
        val path = font.ellipsize(folder?.path.orEmpty(), width - 30)
        guiGraphics.drawString(font, path, width / 2 - font.width(path) / 2, 22, MUTED)
        val empty = when {
            files == null -> "permalan.settings.loading"
            files.orEmpty().isEmpty() -> "permalan.settings.appearance.no_images"
            else -> return
        }
        guiGraphics.drawCenteredString(font, Component.translatable(empty), width / 2, (listTop + listBottom) / 2, MUTED)
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private inner class FileList(private val column: Int) :
        RowList<FileRow>(Minecraft.getInstance(), this@ImageFileScreen.width, listBottom - listTop, listTop, ITEM_HEIGHT) {
        override fun getRowWidth(): Int = column
    }

    private inner class FileRow(name: String, action: () -> Unit) : ContainerObjectSelectionList.Entry<FileRow>() {
        private val button = Button.builder(Component.literal(font.ellipsize(name, ROW_TEXT_WIDTH))) { action() }
            .bounds(0, 0, 0, HoplineUi.BUTTON_HEIGHT).build()

        override fun render(
            guiGraphics: GuiGraphics,
            index: Int,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) {
            button.x = left
            button.y = top
            button.width = width - 4
            button.render(guiGraphics, mouseX, mouseY, partialTick)
        }

        override fun children(): List<GuiEventListener> = listOf(button)

        override fun narratables(): List<NarratableEntry> = listOf(button)
    }

    private companion object {
        const val COLUMN_WIDTH = 300
        const val ROW_TEXT_WIDTH = 230
        const val ITEM_HEIGHT = 24

        /^* Where the player left off, for the next image. ^/
        var lastFolder: File? = File(System.getProperty("user.home") ?: ".").absoluteFile
    }
}
*///?}
