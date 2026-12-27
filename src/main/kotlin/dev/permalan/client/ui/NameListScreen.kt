// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.hopline.compat.scrollY
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.permalan.cloud.StorageBackend
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import java.util.Locale

class NameListScreen(
    private val parent: Screen?,
    private val backend: StorageBackend?,
    private val cloudId: String?,
    private val server: IntegratedServer?,
    private val editable: Boolean,
    private val kind: ListKind = ListKind.WHITELIST,
    private val initialNames: List<String>? = null,
    private val onDone: ((List<String>) -> Unit)? = null,
) : HoplineScreen(
    Component.translatable(
        when (kind) {
            ListKind.WHITELIST -> "permalan.settings.whitelist.title"
            ListKind.PRIORITY_HOSTS -> "permalan.settings.priority_hosts.title"
        }
    )
) {

    enum class ListKind {
        WHITELIST,
        PRIORITY_HOSTS,
    }

    constructor(
        parent: Screen?,
        backend: StorageBackend?,
        cloudId: String?,
        server: IntegratedServer?,
        editable: Boolean,
    ) : this(parent, backend, cloudId, server, editable, ListKind.WHITELIST, null, null)

    private val names = ArrayList<String>()
    private var inputText: String = ""
    private var loading: Boolean = initialNames == null
    private var loadStarted: Boolean = initialNames != null
    private var saving: Boolean = false
    private var loadedSettings: WorldSettings = WorldSettings()
    private var loadedEtag: String? = null
    private var statusMessage: Component? = null
    private var statusColor: Int = COLOR_INFO
    private var listTop: Int = 64
    private var listBottom: Int = 180

    private var nameBox: EditBox? = null
    private var addButton: Button? = null
    private var addOnlineButton: Button? = null
    private var doneButton: Button? = null
    private var listWidget: NameSelectionList? = null

    init {
        if (initialNames != null) {
            names.addAll(WorldSettingsStore.normalizeNames(initialNames))
        }
    }

    override fun init() {
        if (!loadStarted) {
            loadStarted = true
            startAsyncLoad()
        }

        val centerX = width / 2
        val left = centerX - COLUMN_WIDTH / 2
        var y = 24

        if (!editable) {
            y += 14
        }

        if (editable) {
            val boxWidth = COLUMN_WIDTH - ADD_BTN_WIDTH - GAP
            val box = EditBox(
                font,
                left,
                y,
                boxWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.list.name_hint"),
            )
            box.setMaxLength(16)
            box.setHint(Component.translatable("permalan.settings.list.name_hint"))
            box.value = inputText
            box.setEditable(!loading && !saving)
            box.setResponder { text ->
                inputText = text
                addButton?.active = !loading && !saving && text.isNotBlank()
            }
            addRenderableWidget(box)
            nameBox = box

            val addBtn = Button.builder(Component.translatable("permalan.settings.list.add")) {
                addTypedName()
            }.bounds(left + boxWidth + GAP, y, ADD_BTN_WIDTH, BUTTON_HEIGHT).build()
            addBtn.active = !loading && !saving && inputText.isNotBlank()
            addButton = addBtn
            addRenderableWidget(addBtn)
            y += BUTTON_HEIGHT + 4

            val onlineBtn = Button.builder(Component.translatable("permalan.settings.list.add_online")) {
                addOnlinePlayers()
            }.bounds(left, y, COLUMN_WIDTH, BUTTON_HEIGHT).build()
            onlineBtn.active = !loading && !saving && server != null
            addOnlineButton = onlineBtn
            addRenderableWidget(onlineBtn)
            y += BUTTON_HEIGHT + 6
        } else {
            nameBox = null
            addButton = null
            addOnlineButton = null
        }

        listTop = y
        val bottomReserved = if (statusMessage != null || kind == ListKind.PRIORITY_HOSTS) 46 else 32
        listBottom = (height - bottomReserved).coerceAtLeast(listTop + 40)

        val list = NameSelectionList(
            Minecraft.getInstance(),
            width,
            listBottom - listTop,
            listTop,
            ITEM_HEIGHT,
        )
        listWidget = list
        addRenderableWidget(list)
        refreshListEntries(preserveScroll = false)

        val btnY = height - 26
        if (editable) {
            val halfW = (COLUMN_WIDTH - GAP) / 2
            val doneBtn = Button.builder(Component.translatable("permalan.settings.list.done")) {
                handleDone()
            }.bounds(left, btnY, halfW, BUTTON_HEIGHT).build()
            doneBtn.active = !loading && !saving && (onDone != null || (backend != null && cloudId != null))
            doneButton = doneBtn
            addRenderableWidget(doneBtn)

            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.cancel")) {
                    onClose()
                }.bounds(left + halfW + GAP, btnY, halfW, BUTTON_HEIGHT).build()
            )
        } else {
            doneButton = null
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.list.done")) {
                    onClose()
                }.bounds(centerX - 75, btnY, 150, BUTTON_HEIGHT).build()
            )
        }
    }

    //? if >=1.21.9 {
    /*override fun keyPressed(event: net.minecraft.client.input.KeyEvent): Boolean =
        onKey(event.key(), event.scancode(), event.modifiers()) || super.keyPressed(event)
    *///?} else {
    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean =
        onKey(keyCode, scanCode, modifiers) || super.keyPressed(keyCode, scanCode, modifiers)
    //?}

    @Suppress("UNUSED_PARAMETER")
    private fun onKey(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (editable && !loading && !saving && (keyCode == KEY_ENTER || keyCode == KEY_KP_ENTER)) {
            if (nameBox?.isFocused == true && inputText.isNotBlank()) {
                addTypedName()
                return true
            }
        }
        return false
    }

    private fun autoHint(): Component = dev.permalan.handoff.SuccessorService.recommended
        ?.let { Component.translatable("permalan.settings.priority_hosts.auto_hint_now", it) }
        ?: Component.translatable("permalan.settings.priority_hosts.auto_hint")

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, 8, HoplineScreen.TEXT)

        if (!editable) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.settings.read_only"),
                centerX,
                22,
                COLOR_WARN,
            )
        }

        val centerListY = (listTop + listBottom - font.lineHeight) / 2
        if (loading) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.settings.loading"),
                centerX,
                centerListY,
                0xFFAAAAAA.toInt(),
            )
        } else if (names.isEmpty()) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.settings.list.empty"),
                centerX,
                centerListY,
                0xFFAAAAAA.toInt(),
            )
        }

        val status = statusMessage
        if (status != null) {
            MultiLineLabel.create(font, colored(status, statusColor), COLUMN_WIDTH)
                .drawCentered(guiGraphics, centerX, listBottom + 3, font.lineHeight + 1)
        } else if (kind == ListKind.PRIORITY_HOSTS) {
            MultiLineLabel.create(
                font,
                colored(autoHint(), 0xFFAAAAAA.toInt()),
                COLUMN_WIDTH,
            ).drawCentered(guiGraphics, centerX, listBottom + 3, font.lineHeight + 1)
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun startAsyncLoad() {
        val b = backend
        val id = cloudId
        if (b == null || id == null) {
            loading = false
            statusMessage = Component.translatable("permalan.settings.unavailable")
            statusColor = COLOR_ERROR
            return
        }
        SettingsSync.load(
            screen = this,
            backend = b,
            cloudId = id,
            threadName = "PermaLAN-NameList-Load",
            failureLog = "Failed to load name list: {}",
            onRead = {},
            onLoaded = { settings, etag ->
                loadedSettings = settings
                loadedEtag = etag
                names.clear()
                names.addAll(
                    when (kind) {
                        ListKind.WHITELIST -> settings.whitelist
                        ListKind.PRIORITY_HOSTS -> settings.priorityHosts
                    }
                )
                loading = false
                rebuildWidgets()
            },
            onFailed = { e ->
                loading = false
                statusMessage = SettingsSync.loadFailed(e)
                statusColor = COLOR_ERROR
                rebuildWidgets()
            },
        )
    }

    private fun addTypedName() {
        val trimmed = inputText.trim()
        if (!WorldSettingsStore.isValidPlayerName(trimmed)) {
            setStatus(Component.translatable("permalan.settings.list.invalid_name"), COLOR_ERROR)
            return
        }
        if (names.any { it.equals(trimmed, ignoreCase = true) }) {
            setStatus(Component.translatable("permalan.settings.list.duplicate"), COLOR_WARN)
            return
        }
        if (names.size >= WorldSettingsStore.MAX_LIST_SIZE) {
            setStatus(Component.translatable("permalan.settings.list.full"), COLOR_ERROR)
            return
        }
        names.add(trimmed)
        inputText = ""
        nameBox?.value = ""
        addButton?.active = false
        clearStatus()
        refreshListEntries(preserveScroll = true)
    }

    private fun addOnlinePlayers() {
        val srv = server ?: return
        if (srv.isStopped) return
        val mc = Minecraft.getInstance()
        srv.execute {
            val onlineNames = srv.playerList.players.mapNotNull { it.gameProfile.name }
            mc.execute {
                if (mc.currentScreen !== this) return@execute
                var addedAny = false
                var fullReached = false
                for (playerName in onlineNames) {
                    val trimmed = playerName.trim()
                    if (!WorldSettingsStore.isValidPlayerName(trimmed)) continue
                    if (names.any { it.equals(trimmed, ignoreCase = true) }) continue
                    if (names.size >= WorldSettingsStore.MAX_LIST_SIZE) {
                        fullReached = true
                        break
                    }
                    names.add(trimmed)
                    addedAny = true
                }
                if (fullReached) {
                    setStatus(Component.translatable("permalan.settings.list.full"), COLOR_WARN)
                } else if (addedAny) {
                    clearStatus()
                }
                if (addedAny) {
                    refreshListEntries(preserveScroll = true)
                }
            }
        }
    }

    private fun removeAt(index: Int) {
        if (!editable || saving || index !in names.indices) return
        names.removeAt(index)
        clearStatus()
        refreshListEntries(preserveScroll = true)
    }

    private fun handleDone() {
        val callback = onDone
        if (callback != null) {
            callback(WorldSettingsStore.normalizeNames(names))
            Minecraft.getInstance().show(parent)
            return
        }
        val b = backend ?: return
        val id = cloudId ?: return
        if (saving) return

        saving = true
        setStatus(Component.translatable("permalan.settings.saving"), COLOR_INFO)
        rebuildWidgets()

        val normalizedList = WorldSettingsStore.normalizeNames(names)
        val updated = when (kind) {
            ListKind.WHITELIST -> loadedSettings.copy(whitelist = normalizedList)
            ListKind.PRIORITY_HOSTS -> loadedSettings.copy(priorityHosts = normalizedList)
        }
        SettingsSync.save(
            screen = this,
            backend = b,
            cloudId = id,
            server = server,
            expectedEtag = { loadedEtag },
            threadName = "PermaLAN-NameList-Save",
            failureLog = "Failed to save name list: {}",
            prepare = { updated },
            onStored = {},
            onApplied = { saved, etag, unresolved ->
                saving = false
                loadedSettings = saved
                loadedEtag = etag
                if (unresolved.isNotEmpty()) {
                    setStatus(
                        Component.translatable(
                            "permalan.settings.whitelist.unresolved",
                            unresolved.joinToString(", "),
                        ),
                        COLOR_WARN,
                    )
                    rebuildWidgets()
                } else {
                    Minecraft.getInstance().show(parent)
                }
            },
            onSaved = { _, _ ->
                saving = false
                Minecraft.getInstance().show(parent)
            },
            onConflict = { reloaded, newEtag ->
                loadedSettings = reloaded
                loadedEtag = newEtag
                names.clear()
                names.addAll(
                    when (kind) {
                        ListKind.WHITELIST -> reloaded.whitelist
                        ListKind.PRIORITY_HOSTS -> reloaded.priorityHosts
                    }
                )
                saving = false
                setStatus(Component.translatable("permalan.settings.conflict"), COLOR_WARN)
                rebuildWidgets()
            },
            onFailed = { e ->
                saving = false
                setStatus(SettingsSync.saveFailed(e), COLOR_ERROR)
                rebuildWidgets()
            },
        )
    }

    private fun refreshListEntries(preserveScroll: Boolean) {
        val list = listWidget ?: return
        val prevScroll = if (preserveScroll) list.scrollY else 0.0
        list.replaceEntries(names.mapIndexed { idx, playerName -> NameEntry(idx, playerName) })
        if (preserveScroll) {
            list.scrollY = prevScroll
        }
    }

    private fun setStatus(msg: Component, color: Int) {
        val hadStatus = statusMessage != null
        statusMessage = msg
        statusColor = color
        if (!hadStatus) {
            rebuildWidgets()
        }
    }

    private fun clearStatus() {
        if (statusMessage != null) {
            statusMessage = null
            rebuildWidgets()
        }
    }

    private inner class NameSelectionList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<NameEntry>(mc, width, height, y, itemHeight) {
        override fun getRowWidth(): Int = COLUMN_WIDTH
    }

    private inner class NameEntry(
        private val index: Int,
        private val playerName: String,
    ) : ContainerObjectSelectionList.Entry<NameEntry>() {

        private val removeBtn: Button? = if (editable) {
            Button.builder(Component.translatable("permalan.settings.list.remove")) {
                removeAt(index)
            }.bounds(0, 0, REMOVE_BTN_WIDTH, ITEM_BTN_HEIGHT).build().apply {
                active = !saving
            }
        } else {
            null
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
            val textY = top + (height - font.lineHeight) / 2
            val isRecommended = kind == ListKind.PRIORITY_HOSTS &&
                dev.permalan.handoff.SuccessorService.recommended?.equals(playerName, ignoreCase = true) == true
            val badge = if (isRecommended) {
                " · " + Component.translatable("permalan.settings.priority_hosts.recommended").string
            } else {
                ""
            }
            val badgeW = if (isRecommended) font.width(badge) else 0
            val maxNameW = (if (removeBtn != null) width - REMOVE_BTN_WIDTH - 12 else width - 8) - badgeW
            val clipped = font.ellipsize(playerName, maxNameW.coerceAtLeast(16))
            guiGraphics.drawString(font, clipped, left + 4, textY, HoplineScreen.TEXT, false)
            if (isRecommended) {
                guiGraphics.drawString(font, badge, left + 4 + font.width(clipped), textY, HoplineScreen.GOOD, false)
            }

            if (removeBtn != null) {
                removeBtn.x = left + width - REMOVE_BTN_WIDTH - 2
                removeBtn.y = top + (height - ITEM_BTN_HEIGHT) / 2
                removeBtn.active = !saving
                removeBtn.render(guiGraphics, mouseX, mouseY, partialTick)
            }
        }

        override fun children(): List<GuiEventListener> =
            if (removeBtn != null) listOf(removeBtn) else emptyList()

        override fun narratables(): List<NarratableEntry> =
            if (removeBtn != null) listOf(removeBtn) else emptyList()
    }

    private companion object {
        private const val COLUMN_WIDTH = 300
        private const val ADD_BTN_WIDTH = 74
        private const val REMOVE_BTN_WIDTH = 64
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val ITEM_BTN_HEIGHT = 18
        private const val ITEM_HEIGHT = 22
        private const val GAP = 6
        private const val COLOR_INFO = HoplineScreen.TEXT
        private const val COLOR_WARN = HoplineUi.WARN
        private const val COLOR_ERROR = HoplineScreen.ERROR
        private const val KEY_ENTER = 257
        private const val KEY_KP_ENTER = 335
    }
}
