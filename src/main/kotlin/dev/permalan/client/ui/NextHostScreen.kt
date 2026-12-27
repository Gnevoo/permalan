// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.multiLineLabel
import dev.hopline.compat.scrollY
import dev.hopline.compat.show
import dev.permalan.cloud.StorageBackend
import dev.permalan.handoff.CopyStage
import dev.permalan.handoff.Fitness
import dev.permalan.handoff.HandoffOverview
import dev.permalan.world.WorldSettingsStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * Who goes on with the game when the host leaves, and how far their copy of the world is. The host can turn the fast
 * change off here and say whom it prefers. With [onDone] what is set goes back to the caller, otherwise it is saved.
 */
class NextHostScreen(
    private val parent: Screen?,
    private val backend: StorageBackend?,
    private val cloudId: String?,
    private val server: IntegratedServer?,
    private val editable: Boolean,
    enabled: Boolean,
    preferred: List<String>,
    private val onDone: ((enabled: Boolean, preferred: List<String>) -> Unit)? = null,
) : HoplineScreen(Component.translatable("permalan.next_host.title")) {

    private var enabled: Boolean = enabled
    private var preferred: List<String> = preferred
    private var saving: Boolean = false
    private var statusMessage: Component? = null
    private var statusColor: Int = COLOR_INFO
    private var shown: HandoffOverview? = null

    @Volatile
    private var etag: String? = null

    private var listWidget: GuestList? = null
    private var listTop: Int = 98
    private var listBottom: Int = 128

    override fun init() {
        shown = HandoffOverview.current
        val centerX = width / 2
        val left = centerX - COLUMN_WIDTH / 2

        val enabledBtn = yesNoBuilder(enabled)
            .create(
                left,
                24,
                COLUMN_WIDTH,
                BUTTON_HEIGHT,
                Component.translatable("permalan.next_host.enabled"),
            ) { _, value ->
                enabled = value
            }
        enabledBtn.setTooltip(Tooltip.create(Component.translatable("permalan.next_host.enabled.tooltip")))
        enabledBtn.active = editable && !saving
        addRenderableWidget(enabledBtn)

        listTop = 98
        listBottom = (height - 54).coerceAtLeast(listTop + 30)
        val list = GuestList(
            Minecraft.getInstance(),
            width,
            listBottom - listTop,
            listTop,
            ITEM_HEIGHT,
        )
        listWidget = list
        addRenderableWidget(list)
        refreshListEntries(preserveScroll = false)

        val preferredBtn = Button.builder(
            Component.translatable("permalan.next_host.preferred", preferred.size)
        ) {
            Minecraft.getInstance().show(
                NameListScreen(
                    parent = this,
                    backend = backend,
                    cloudId = cloudId,
                    server = server,
                    editable = editable && !saving,
                    kind = NameListScreen.ListKind.PRIORITY_HOSTS,
                    initialNames = preferred,
                ) { preferred = it }
            )
        }.bounds(left, height - 50, COLUMN_WIDTH, BUTTON_HEIGHT).build()
        preferredBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.priority_hosts")))
        preferredBtn.active = !saving
        addRenderableWidget(preferredBtn)

        val btnY = height - 26
        if (editable) {
            val halfW = (COLUMN_WIDTH - GAP) / 2
            val doneBtn = Button.builder(Component.translatable("permalan.settings.list.done")) {
                done()
            }.bounds(left, btnY, halfW, BUTTON_HEIGHT).build()
            doneBtn.active = !saving
            addRenderableWidget(doneBtn)

            val cancelBtn = Button.builder(Component.translatable("permalan.settings.cancel")) {
                onClose()
            }.bounds(left + halfW + GAP, btnY, halfW, BUTTON_HEIGHT).build()
            cancelBtn.active = !saving
            addRenderableWidget(cancelBtn)
        } else {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.list.done")) {
                    onClose()
                }.bounds(centerX - 75, btnY, 150, BUTTON_HEIGHT).build()
            )
        }
    }

    override fun tick() {
        super.tick()
        val now = HandoffOverview.current
        if (now == shown) return
        shown = now
        if (onDone == null && !editable && now != null) follow(now)
        refreshListEntries(preserveScroll = true)
    }

    /** A guest sees what the host has set, also when that changes while this is open. */
    private fun follow(now: HandoffOverview) {
        val on = now.stage != CopyStage.OFF
        if (on == enabled && now.preferred == preferred) return
        enabled = on
        preferred = now.preferred
        rebuildWidgets()
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val left = centerX - COLUMN_WIDTH / 2
        guiGraphics.drawCenteredString(font, title, centerX, 8, HoplineScreen.TEXT)

        val o = shown
        if (o != null) {
            val hostText = Component.translatable("permalan.next_host.host", displayName(o.host))
            guiGraphics.drawString(font, hostText, left, 50, HoplineScreen.TEXT, false)
            val nextValue = o.next?.let { displayName(it) } ?: Component.translatable("permalan.next_host.next.none").string
            val nextText = Component.translatable("permalan.next_host.next", nextValue)
            guiGraphics.drawString(font, nextText, left, 61, HoplineScreen.TEXT, false)
        }

        val status = statusMessage
        val (text, color) = if (status != null) status to statusColor else state(o)
        multiLineLabel(font, COLUMN_WIDTH, 2, colored(text, color))
            .drawCentered(guiGraphics, centerX, 74, font.lineHeight + 1)
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun done() {
        val callback = onDone
        if (callback != null) {
            callback(enabled, preferred)
            Minecraft.getInstance().show(parent)
            return
        }
        val b = backend ?: return
        val id = cloudId ?: return
        if (saving) return

        saving = true
        statusMessage = Component.translatable("permalan.settings.saving")
        statusColor = COLOR_INFO
        rebuildWidgets()

        SettingsSync.save(
            screen = this,
            backend = b,
            cloudId = id,
            server = server,
            expectedEtag = { etag },
            threadName = "PermaLAN-NextHost-Save",
            failureLog = "Failed to save the next host settings: {}",
            prepare = {
                val (fresh, tag) = WorldSettingsStore.read(b, id)
                etag = tag
                fresh.copy(fastHandoff = enabled, priorityHosts = preferred)
            },
            onStored = {},
            onApplied = { _, _, _ -> Minecraft.getInstance().show(parent) },
            onSaved = { _, _ -> Minecraft.getInstance().show(parent) },
            onConflict = { _, _ ->
                saving = false
                statusMessage = Component.translatable("permalan.settings.conflict")
                statusColor = COLOR_WARN
                rebuildWidgets()
            },
            onFailed = { e ->
                saving = false
                statusMessage = SettingsSync.saveFailed(e)
                statusColor = COLOR_ERROR
                rebuildWidgets()
            },
        )
    }

    private fun state(o: HandoffOverview?): Pair<Component, Int> = when (o?.stage) {
        null -> Component.translatable("permalan.next_host.state.unknown") to COLOR_GRAY
        CopyStage.OFF -> Component.translatable("permalan.next_host.state.off") to COLOR_GRAY
        CopyStage.NOBODY -> if (o.guests.isEmpty()) {
            Component.translatable("permalan.next_host.state.alone") to COLOR_GRAY
        } else {
            Component.translatable("permalan.next_host.state.nobody") to COLOR_WARN
        }
        CopyStage.WAITING -> Component.translatable("permalan.next_host.state.waiting") to COLOR_WARN
        CopyStage.DOWNLOADING -> Component.translatable("permalan.next_host.state.downloading", o.amount) to COLOR_WARN
        CopyStage.OPENING -> Component.translatable("permalan.next_host.state.opening") to COLOR_WARN
        CopyStage.CATCHING_UP -> Component.translatable("permalan.next_host.state.catching_up", o.amount) to COLOR_WARN
        CopyStage.SLOW -> Component.translatable("permalan.next_host.state.slow") to HoplineScreen.GOOD
        CopyStage.READY -> Component.translatable("permalan.next_host.state.ready") to HoplineScreen.GOOD
    }

    private fun displayName(name: String): String =
        if (name.equals(Minecraft.getInstance().user.name, ignoreCase = true)) {
            Component.translatable("permalan.next_host.you", name).string
        } else {
            name
        }

    private fun yesNoBuilder(initial: Boolean): CycleButton.Builder<Boolean> =
        cycleOf(listOf(true, false), initial) { value ->
            Component.translatable(if (value) "permalan.settings.yes" else "permalan.settings.no")
        }

    private fun refreshListEntries(preserveScroll: Boolean) {
        val list = listWidget ?: return
        val prevScroll = if (preserveScroll) list.scrollY else 0.0
        val o = shown
        list.replaceEntries(o?.guests?.map { GuestEntry(it, o.next) }.orEmpty())
        if (preserveScroll) {
            list.scrollY = prevScroll
        }
    }

    private inner class GuestList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<GuestEntry>(mc, width, height, y, itemHeight) {
        override fun getRowWidth(): Int = COLUMN_WIDTH
    }

    private inner class GuestEntry(
        private val guest: HandoffOverview.Guest,
        private val nextName: String?,
    ) : ContainerObjectSelectionList.Entry<GuestEntry>() {

        //? if >=1.21.9 {
        /*override fun renderContent(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) {
            drawRow(guiGraphics, contentY, contentX, contentWidth, contentHeight)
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
        ) = drawRow(guiGraphics, top, left, width, height)
        //?}

        private fun drawRow(
            guiGraphics: GuiGraphics,
            top: Int,
            left: Int,
            width: Int,
            height: Int,
        ) {
            val textY = top + (height - font.lineHeight) / 2
            val isPreferred = preferred.any { it.equals(guest.name, ignoreCase = true) }
            val leftText = (if (isPreferred) "★ " else "") + displayName(guest.name)

            val (rightText, rightColor) = if (guest.name == nextName) {
                Component.translatable("permalan.next_host.fitness.next").string to HoplineScreen.GOOD
            } else {
                val color = when (guest.fitness) {
                    Fitness.ABLE -> HoplineScreen.TEXT
                    Fitness.CHECKING -> COLOR_GRAY
                    else -> COLOR_WARN
                }
                Component.translatable(
                    "permalan.next_host.fitness." + guest.fitness.name.lowercase(Locale.ROOT)
                ).string to color
            }

            val rightW = font.width(rightText)
            val maxLeftW = (width - 16 - rightW).coerceAtLeast(16)
            val clipped = font.ellipsize(leftText, maxLeftW)
            guiGraphics.drawString(font, clipped, left + 4, textY, HoplineScreen.TEXT, false)
            guiGraphics.drawString(font, rightText, left + width - 4 - rightW, textY, rightColor, false)
        }

        override fun children(): List<GuiEventListener> = emptyList()

        override fun narratables(): List<NarratableEntry> = emptyList()
    }

    private companion object {
        private const val COLUMN_WIDTH = 300
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val ITEM_HEIGHT = 16
        private const val GAP = 6
        private const val COLOR_INFO = HoplineScreen.TEXT
        private const val COLOR_WARN = HoplineUi.WARN
        private const val COLOR_ERROR = HoplineScreen.ERROR
        private val COLOR_GRAY = 0xFFAAAAAA.toInt()
    }
}
