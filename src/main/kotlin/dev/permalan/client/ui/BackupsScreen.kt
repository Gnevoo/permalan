// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.openFolder
import dev.hopline.compat.show
import dev.hopline.compat.scrollY
import dev.permalan.PermaLan
import dev.permalan.backup.BackupEntry
import dev.permalan.backup.BackupKind
import dev.permalan.backup.BackupStore
import dev.permalan.compat.InputCodes
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import kotlin.math.ceil

class BackupsScreen(
    private val parent: Screen?,
    private val store: BackupStore,
    private val savesDir: Path,
) : HoplineScreen(Component.translatable("permalan.backups.title")) {

    private var entries: List<BackupEntry> = emptyList()
    private var selectedName: String? = null
    private var statusMessage: Component? = null
    private var statusColor: Int = COLOR_INFO
    private var busy: Boolean = false
    private var listTop: Int = LIST_TOP
    private var listBottom: Int = 160

    private var listWidget: BackupSelectionList? = null
    private var restoreButton: Button? = null
    private var keepButton: Button? = null
    private var deleteButton: Button? = null
    private var retentionButton: Button? = null
    private var openFolderButton: Button? = null

    // Fit narrow screens (large GUI scale): never wider than the screen.
    private val buttonWidth: Int get() = minOf(MAX_BUTTON_WIDTH, (width - 16 - 2 * GAP) / 3)
    private val totalWidth: Int get() = 3 * buttonWidth + 2 * GAP
    private val listRowWidth: Int get() = minOf(MAX_ROW_WIDTH, width - 24)
    private fun subtitleLines() = font.split(Component.translatable("permalan.backups.subtitle"), width - 20)

    override fun init() {
        val centerX = width / 2
        val left = centerX - totalWidth / 2

        reloadEntries()

        listTop = maxOf(LIST_TOP, TITLE_Y + 12, SUBTITLE_Y + subtitleLines().size * (font.lineHeight + 1) + 6)
        listBottom = (height - 58).coerceAtLeast(listTop + ROW_HEIGHT)

        val list = BackupSelectionList(
            Minecraft.getInstance(),
            width,
            listBottom - listTop,
            listTop,
            ROW_HEIGHT,
        )
        listWidget = list
        addRenderableWidget(list)
        populateList()

        val row1Y = height - 52
        val row2Y = height - 28
        val col2 = left + buttonWidth + GAP
        val col3 = left + 2 * (buttonWidth + GAP)

        val restore = Button.builder(Component.translatable("permalan.backups.restore")) {
            restoreSelected()
        }.bounds(left, row1Y, buttonWidth, BUTTON_HEIGHT).build()
        restoreButton = restore
        addRenderableWidget(restore)

        val keep = Button.builder(keepLabel(selectedEntry())) {
            toggleKeep()
        }.bounds(col2, row1Y, buttonWidth, BUTTON_HEIGHT).build()
        keepButton = keep
        addRenderableWidget(keep)

        val delete = Button.builder(Component.translatable("permalan.backups.delete")) {
            confirmDelete()
        }.bounds(col3, row1Y, buttonWidth, BUTTON_HEIGHT).build()
        deleteButton = delete
        addRenderableWidget(delete)

        val retentionWidth = retentionButtonWidth()
        val row2Total = retentionWidth + 2 * buttonWidth + 2 * GAP
        val row2Left = ((width - row2Total) / 2).coerceAtLeast(ROW_MARGIN)
        val row2Col2 = row2Left + retentionWidth + GAP
        val row2Col3 = row2Col2 + buttonWidth + GAP

        val retention = Button.builder(retentionText()) {
            cycleRetention()
        }.bounds(row2Left, row2Y, retentionWidth, BUTTON_HEIGHT).build()
        retentionButton = retention
        addRenderableWidget(retention)

        val openFolder = Button.builder(Component.translatable("permalan.backups.open_folder")) {
            openBackupsFolder()
        }.bounds(row2Col2, row2Y, buttonWidth, BUTTON_HEIGHT).build()
        openFolderButton = openFolder
        addRenderableWidget(openFolder)

        addRenderableWidget(
            Button.builder(Component.translatable("gui.back")) {
                onClose()
            }.bounds(row2Col3, row2Y, buttonWidth, BUTTON_HEIGHT).build()
        )

        updateActions()
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)

        val status = statusMessage
        if (status != null) {
            guiGraphics.drawCenteredString(font, status, centerX, SUBTITLE_Y, statusColor)
        } else {
            subtitleLines().forEachIndexed { i, line ->
                guiGraphics.drawCenteredString(font, line, centerX, SUBTITLE_Y + i * (font.lineHeight + 1), COLOR_SUBTITLE)
            }
        }

        if (entries.isEmpty() && !busy) {
            val emptyY = (listTop + listBottom - font.lineHeight) / 2
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.backups.empty"),
                centerX,
                emptyY,
                COLOR_SUBTITLE,
            )
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    // ---- Store operations (all exceptions caught, logged and shown in red) ----

    private fun reloadEntries() {
        try {
            entries = store.list()
        } catch (t: Exception) {
            entries = emptyList()
            showError("list backups", t)
        }
        if (selectedName != null && entries.none { it.name == selectedName }) {
            selectedName = null
        }
    }

    private fun refresh() {
        reloadEntries()
        populateList()
        retentionButton?.message = retentionText()
        updateActions()
    }

    private fun populateList() {
        val list = listWidget ?: return
        list.replaceRows(entries.map { BackupRow(it) }, selectedName)
    }

    private fun selectedEntry(): BackupEntry? = listWidget?.getSelected()?.item

    private fun keepLabel(entry: BackupEntry?): Component =
        if (entry?.kept == true) {
            Component.translatable("permalan.backups.unkeep")
        } else {
            Component.translatable("permalan.backups.keep")
        }

    private fun retentionLabel(days: Int): Component =
        if (days <= 0) {
            Component.translatable("permalan.backups.never")
        } else {
            Component.translatable(
                "permalan.backups.retention",
                Component.translatable("permalan.backups.days", days),
            )
        }

    private fun retentionText(): Component {
        val days = try {
            store.retentionDays
        } catch (t: Exception) {
            return Component.literal(t.message ?: t.javaClass.simpleName)
        }
        return retentionLabel(days)
    }

    /**
     * Width of the retention button: wide enough for its longest label, at least the width of
     * the other buttons, and never so wide that its row would leave the screen.
     */
    private fun retentionButtonWidth(): Int {
        val widest = RETENTION_OPTIONS.maxOf { font.width(retentionLabel(it)) }
        val preferred = maxOf(buttonWidth, widest + LABEL_PAD)
        val room = width - 2 * ROW_MARGIN - 2 * buttonWidth - 2 * GAP
        return preferred.coerceAtMost(maxOf(buttonWidth, room))
    }

    private fun updateActions() {
        val selected = selectedEntry()
        val enabled = !busy
        restoreButton?.active = enabled && selected != null
        keepButton?.active = enabled && selected != null
        deleteButton?.active = enabled && selected != null
        retentionButton?.active = enabled
        openFolderButton?.active = enabled
        keepButton?.message = keepLabel(selected)
    }

    private fun showError(what: String, t: Throwable) {
        val message = t.message ?: t.javaClass.simpleName
        PermaLan.LOG.warn("Backups screen: {} failed: {}", what, message)
        statusMessage = Component.literal(message)
        statusColor = COLOR_ERROR
    }

    private fun restoreSelected() {
        val entry = selectedEntry() ?: return
        if (busy) return
        busy = true
        statusMessage = Component.translatable("permalan.backups.restoring")
        statusColor = COLOR_INFO
        updateActions()

        val mc = Minecraft.getInstance()
        CompletableFuture.supplyAsync { store.restoreAsWorld(entry.name, savesDir) }
            .whenComplete { levelId, thrown ->
                mc.execute {
                    busy = false
                    if (thrown == null) {
                        statusMessage = Component.translatable("permalan.backups.restored", store.restoredDisplayName(entry.worldName, entry.createdAtMillis))
                        statusColor = COLOR_OK
                    } else {
                        val cause = unwrap(thrown)
                        PermaLan.LOG.warn(
                            "Backups screen: restoring backup {} failed: {}",
                            entry.name,
                            cause.message,
                        )
                        statusMessage = Component.translatable(
                            "permalan.backups.restore_failed",
                            cause.message ?: cause.javaClass.simpleName,
                        )
                        statusColor = COLOR_ERROR
                    }
                    updateActions()
                }
            }
    }

    private fun unwrap(t: Throwable): Throwable {
        var current: Throwable = t
        while ((current is CompletionException || current is ExecutionException) && current.cause != null) {
            current = current.cause!!
        }
        return current
    }

    private fun toggleKeep() {
        val entry = selectedEntry() ?: return
        if (busy) return
        try {
            store.setKept(entry.name, !entry.kept)
            statusMessage = null
        } catch (t: Exception) {
            showError("keeping/unkeeping ${entry.name}", t)
            return
        }
        refresh()
    }

    private fun cycleRetention() {
        if (busy) return
        val current = try {
            store.retentionDays
        } catch (t: Exception) {
            showError("reading retention", t)
            return
        }
        val index = RETENTION_OPTIONS.indexOf(current)
        val next = if (index >= 0) {
            RETENTION_OPTIONS[(index + 1) % RETENTION_OPTIONS.size]
        } else {
            val higher = RETENTION_OPTIONS.firstOrNull { it > current }
            higher ?: RETENTION_OPTIONS.last()
        }
        try {
            store.retentionDays = next
            statusMessage = null
        } catch (t: Exception) {
            showError("changing retention", t)
            return
        }
        refresh()
    }

    private fun openBackupsFolder() {
        try {
            Files.createDirectories(store.dir)
            openFolder(store.dir.toFile())
        } catch (t: Exception) {
            showError("opening the backups folder", t)
        }
    }

    private fun confirmDelete() {
        val entry = selectedEntry() ?: return
        if (busy) return
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    if (confirmed) {
                        try {
                            store.delete(entry.name)
                            statusMessage = null
                        } catch (t: Exception) {
                            showError("deleting ${entry.name}", t)
                        }
                    }
                    mc.show(this)
                },
                Component.translatable("permalan.backups.delete_confirm.title"),
                Component.translatable("permalan.backups.delete_confirm.body", entry.worldName + " (" + formatDate(entry.createdAtMillis) + ")"),
                Component.translatable("permalan.backups.delete"),
                Component.translatable("gui.cancel"),
            )
        )
    }

    // ---- Rendering helpers ----

    private fun formatDate(millis: Long): String =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", gameLocale())
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(millis))

    private fun formatSize(bytes: Long): String =
        if (bytes >= 1_048_576L) {
            String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
        } else {
            String.format(Locale.ROOT, "%d KB", bytes / 1024L)
        }

    private fun kindLabel(kind: BackupKind): String = Component.translatable(
        when (kind) {
            BackupKind.REPLACED -> "permalan.backups.kind.replaced"
            BackupKind.UNSYNCED -> "permalan.backups.kind.unsynced"
            BackupKind.MODS -> "permalan.backups.kind.mods"
        }
    ).string

    /** When a not-kept backup expires, or null. Reads backups.json from disk, so rows cache it. */
    private fun expiresAtOf(entry: BackupEntry): Long? =
        try {
            store.expiresAtMillis(entry)
        } catch (t: Exception) {
            null
        }

    private fun daysLeft(expiresAt: Long?): Int? =
        expiresAt?.let { ceil((it - System.currentTimeMillis()) / 86_400_000.0).toInt().coerceAtLeast(0) }

    /** Third row of a backup: text plus its colour, or null when there is nothing to show. */
    private fun retentionLine(kept: Boolean, daysLeft: Int?): Pair<String, Int>? = when {
        kept -> Component.translatable("permalan.backups.kept").string to COLOR_KEPT
        daysLeft == null -> null
        else -> Component.translatable("permalan.backups.expires", daysLeft).string to COLOR_EXPIRES
    }

    private fun fit(text: String, maxWidth: Int): String = font.ellipsize(text, maxWidth)

    // ---- List and rows ----

    private inner class BackupSelectionList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<BackupRow>(mc, width, height, y, itemHeight) {

        override fun getRowWidth(): Int = listRowWidth

        override fun setSelected(entry: BackupRow?) {
            super.setSelected(entry)
            selectedName = entry?.item?.name
            updateActions()
        }

        fun replaceRows(rows: List<BackupRow>, selectName: String?) {
            val prevScroll = scrollY
            replaceEntries(rows)
            val target = if (selectName != null) {
                children().firstOrNull { it.item.name == selectName }
            } else {
                null
            }
            setSelected(target)
            scrollY = prevScroll
        }
    }

    private inner class BackupRow(
        val item: BackupEntry,
    ) : ContainerObjectSelectionList.Entry<BackupRow>() {

        private val line2 = kindLabel(item.kind) + "  ·  " + formatDate(item.createdAtMillis) + "  ·  " + formatSize(item.sizeBytes)

        // Read once per row instead of once per frame: it parses backups.json from disk.
        private val expiresAt: Long? = if (item.kept) null else expiresAtOf(item)
        private var cachedText: RowText? = null

        /** The row's fitted lines; rebuilt only when the width or the days left change. */
        private fun rowText(maxWidth: Int): RowText {
            val days = daysLeft(expiresAt)
            cachedText?.let { if (it.maxWidth == maxWidth && it.daysLeft == days) return it }
            return RowText(
                maxWidth = maxWidth,
                daysLeft = days,
                name = fit(item.worldName, maxWidth),
                line2 = fit(line2, maxWidth),
                line3 = retentionLine(item.kept, days)?.let { (line, color) -> fit(line, maxWidth) to color },
            ).also { cachedText = it }
        }

        //? if >=1.21.9 {
        /*override fun renderContent(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) {
            drawRow(guiGraphics, contentY, contentX, contentWidth, contentHeight, mouseX, mouseY, hovering, partialTick)
        }
        *///?} else {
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
        ) = drawRow(guiGraphics, top, left, width, height, mouseX, mouseY, hovering, partialTick)
        //?}

        @Suppress("UNUSED_PARAMETER")
        private fun drawRow(
            guiGraphics: GuiGraphics,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
            mouseX: Int,
            mouseY: Int,
            hovering: Boolean,
            partialTick: Float,
        ) {
            val maxWidth = width - 8
            val x = left + 4
            if (item.name == selectedName) {
                // ContainerObjectSelectionList draws no selection: outline the selected row.
                guiGraphics.fill(left - 2, top - 2, left + width + 2, top + height + 2, HoplineUi.GRAY)
                guiGraphics.fill(left - 1, top - 1, left + width + 1, top + height + 1, 0xFF000000.toInt())
            }

            val text = rowText(maxWidth)
            guiGraphics.drawString(font, text.name, x, top + 2, HoplineScreen.TEXT, false)
            guiGraphics.drawString(font, text.line2, x, top + 12, COLOR_LINE2, false)
            text.line3?.let { (line, color) ->
                guiGraphics.drawString(font, line, x, top + 22, color, false)
            }
        }

        //? if >=1.21.9 {
        /*override fun mouseClicked(event: net.minecraft.client.input.MouseButtonEvent, doubleClick: Boolean): Boolean = onRowClick(event.button())
        *///?} else
        override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean = onRowClick(button)

        private fun onRowClick(button: Int): Boolean {
            if (button == InputCodes.LEFT_BUTTON) {
                listWidget?.setSelected(this)
                return true
            }
            return false
        }

        override fun children(): List<GuiEventListener> = emptyList()

        override fun narratables(): List<NarratableEntry> = emptyList()
    }

    private companion object {
        private const val MAX_ROW_WIDTH = 368
        private const val MAX_BUTTON_WIDTH = 120
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val GAP = 4
        private const val LABEL_PAD = 12
        private const val ROW_MARGIN = 8
        private const val ROW_HEIGHT = 36
        private const val TITLE_Y = 8
        private const val LIST_TOP = 40
        private const val SUBTITLE_Y = 22
        private const val COLOR_INFO = HoplineScreen.TEXT
        private const val COLOR_OK = HoplineUi.SUCCESS
        private const val COLOR_KEPT = HoplineUi.SUCCESS
        private const val COLOR_EXPIRES = HoplineUi.ORANGE
        private const val COLOR_ERROR = HoplineScreen.ERROR
        private const val COLOR_LINE2 = HoplineScreen.MUTED
        private const val COLOR_SUBTITLE = HoplineScreen.MUTED
        private val RETENTION_OPTIONS = intArrayOf(7, 15, 30, 60, 90, 0)
    }
}

/** Locale of the language the game is shown in, so months follow it. */
internal fun gameLocale(): Locale {
    val code = Minecraft.getInstance().options.languageCode.orEmpty()
    return when {
        code.isBlank() -> Locale.getDefault()
        code == "esan" -> Locale.forLanguageTag("es-ES") // Andalusian, which Java does not know
        else -> Locale.forLanguageTag(code.replace('_', '-'))
    }
}

/** A backup row's text, already fitted to [maxWidth]. */
private data class RowText(
    val maxWidth: Int,
    val daysLeft: Int?,
    val name: String,
    val line2: String,
    val line3: Pair<String, Int>?,
)
