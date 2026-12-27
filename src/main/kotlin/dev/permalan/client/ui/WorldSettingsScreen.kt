// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.HookRegistration
import dev.hopline.client.ui.CachedLabel
import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.ellipsize
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.buildTabBar
import dev.hopline.compat.currentScreen
import dev.hopline.compat.show
import dev.hopline.compat.drawCentered
import dev.hopline.compat.pushPose
import dev.hopline.compat.popPose
import dev.hopline.compat.translate
import dev.hopline.compat.blitTexture
import dev.hopline.compat.colored
import dev.hopline.compat.cycleBuilder
import dev.hopline.update.UpdateChecker
import com.mojang.blaze3d.platform.NativeImage
import dev.permalan.PermaLan
import dev.permalan.access.LocalAccess
import dev.permalan.access.Permission
import dev.permalan.access.WorldAuthority
import dev.permalan.client.PermaLanClient
import dev.permalan.client.setup.GoogleDriveOneClickScreen
import dev.permalan.cloud.StorageBackend
import dev.permalan.cloud.gdrive.revokeGoogleToken
import dev.permalan.compat.DrawnWidget
import dev.permalan.config.CloudAccount
import dev.permalan.world.ServerAppearance
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsStore
import java.nio.file.Paths
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.components.MultiLineTextWidget
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.tabs.GridLayoutTab
import net.minecraft.client.gui.components.tabs.Tab
import net.minecraft.client.gui.components.tabs.TabManager
import net.minecraft.client.gui.components.tabs.TabNavigationBar
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.screens.FaviconTexture
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.storage.LevelResource
import java.nio.file.Files
import java.nio.file.Path

/**
 * World settings, split into vanilla tabbed pages (Access, Permissions, Game, Skins, Cloud and Appearance).
 *
 * The whole widget tree lives in a coordinate space shifted up by [TITLE_BAND] so that the vanilla
 * [TabNavigationBar] (which always arranges itself at y = 0) can sit under the screen title: widgets
 * are rendered translated down by [TITLE_BAND] and mouse coordinates are translated up by the same
 * amount. The background is drawn untranslated so the dimming covers the title band too.
 */
class WorldSettingsScreen(
    private val parent: Screen?,
    private val backend: StorageBackend?,
    private val cloudId: String?,
    private val server: IntegratedServer?,
    private val editable: Boolean,
) : HoplineScreen(Component.translatable("permalan.settings.title")) {

    private var loading: Boolean = true
    private var loadStarted: Boolean = false
    private var saving: Boolean = false
    private var draft: WorldSettings = WorldSettings()
    private var loadedEtag: String? = null
    private var statusMessage: Component? = null
    private var statusColor: Int = COLOR_INFO

    // Pending appearance changes
    private var pendingIcon: ByteArray? = null
    private var iconCleared: Boolean = false
    private var storedIconBytes: ByteArray? = null
    private var iconBusy: Boolean = false

    // Live preview texture for the server-list-like preview box
    private var previewFavicon: FaviconTexture? = null
    private var faviconSource: ByteArray? = null

    // Tab state (the TabManager survives rebuildWidgets so the current page is kept)
    private val tabManager = TabManager({ widget -> addRenderableWidget(widget) }, { widget -> removeWidget(widget) })
    private var tabNavigationBar: TabNavigationBar? = null
    private var tabsList: List<Tab> = emptyList()
    private var selectedTabIndex: Int = 0
    private var updateListener: HookRegistration? = null

    override fun init() {
        //? if >=1.13 && <1.16
        /*dev.permalan.compat.onFilesDropped(::onFilesDrop)*/
        // Rebuild when the background update check finishes or a version is ignored.
        if (updateListener == null) {
            updateListener = UpdateChecker.addListener {
                if (Minecraft.getInstance().currentScreen === this) rebuildWidgets()
            }
        }
        if (!loadStarted) {
            loadStarted = true
            startAsyncLoad()
        }
        tabNavigationBar = null

        val centerX = width / 2
        val btnY = height - TITLE_BAND - 26

        if (loading) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.cancel")) {
                    onClose()
                }.bounds(centerX - 75, btnY, 150, BUTTON_HEIGHT).build()
            )
            return
        }

        val canEdit = editable && !saving && backend != null && cloudId != null
        val columnWidth = columnWidth()
        val left = (width - columnWidth) / 2
        val halfW = (columnWidth - FOOTER_GAP) / 2
        val rightCol = left + halfW + FOOTER_GAP
        val topOffset = if (editable) TAB_TOP_OFFSET_EDITABLE else TAB_TOP_OFFSET_READONLY

        val tabs = listOf(
            buildAccessTab(columnWidth, canEdit, topOffset),
            buildPermissionsTab(columnWidth, canEdit, topOffset),
            buildGameTab(columnWidth, canEdit, topOffset),
            buildSkinsTab(columnWidth, canEdit, topOffset),
            buildCloudTab(columnWidth, canEdit, topOffset),
            buildAppearanceTab(columnWidth, canEdit, topOffset),
        )

        val previous = tabManager.currentTab
        val previousIndex = tabsList.indexOf(previous).let { if (it >= 0) it else selectedTabIndex }
        tabsList = tabs

        val bar = buildTabBar(tabManager, width, tabs, tabs.map { (it as SettingsTab).title })
        tabNavigationBar = bar
        addRenderableWidget(bar)

        val index = previousIndex.coerceIn(0, tabs.size - 1)
        selectedTabIndex = index
        tabManager.setCurrentTab(tabs[index], false)

        val contentBottom = contentBottom() // widget coordinate of the footer top
        tabManager.setTabArea(
            ScreenRectangle(0, TAB_BAR_HEIGHT, width, (contentBottom - TAB_BAR_HEIGHT).coerceAtLeast(0))
        )

        // Bottom buttons (fixed in the footer)
        if (editable) {
            val saveBtn = Button.builder(Component.translatable("permalan.settings.save")) {
                startAsyncSave()
            }.bounds(left, btnY, halfW, BUTTON_HEIGHT).build()
            saveBtn.active = canEdit
            addRenderableWidget(saveBtn)

            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.cancel")) {
                    onClose()
                }.bounds(rightCol, btnY, halfW, BUTTON_HEIGHT).build()
            )
        } else {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.settings.cancel")) {
                    onClose()
                }.bounds(centerX - 75, btnY, 150, BUTTON_HEIGHT).build()
            )
        }
    }

    //? if >=1.20.5 {
    override fun setInitialFocus() {
        // Do not grab the keyboard on open (tabs and edit boxes stay unfocused until clicked).
    }
    //?}

    //? if >=1.20.2 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
    //?} else
    /*override fun renderBackground(guiGraphics: GuiGraphics) {*/
        // Called from super.render while the widget pose is shifted down by TITLE_BAND; undo that shift
        // so the vanilla background and the dimming fill cover the full physical screen.
        guiGraphics.pushPose()
        guiGraphics.translate(0.0f, -TITLE_BAND.toFloat())
        //? if >=1.20.2 {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
        //?} else
        /*super.renderBackground(guiGraphics)*/
        guiGraphics.popPose()
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        guiGraphics.pushPose()
        guiGraphics.translate(0.0f, TITLE_BAND.toFloat())
        super.render(guiGraphics, mouseX, mouseY - TITLE_BAND, partialTick)
        guiGraphics.popPose()

        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, 6, COLOR_TITLE)

        if (loading) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.settings.loading"),
                centerX,
                height / 2 - font.lineHeight / 2,
                0xFFAAAAAA.toInt(),
            )
            return
        }

        if (!editable) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.settings.read_only"),
                centerX,
                TITLE_BAND + TAB_BAR_HEIGHT + 2,
                COLOR_WARN,
            )
        }

        val status = statusMessage
        if (status != null) {
            val labelWidth = columnWidth()
            statusLabel.get(status, statusColor, labelWidth) {
                dev.hopline.compat.multiLineLabel(font, labelWidth, 2, colored(status, statusColor))
            }.drawCentered(guiGraphics, centerX, height - FOOTER_HEIGHT + 1, LINE_HEIGHT)
        } else {
            // One line per available update, in the footer above the buttons: the tab pages are
            // already full at small windows (854x480 at GUI scale 2). Full notices with buttons
            // live in Hopline's status screen; a transient status message takes this slot while it is shown.
            var noticeY = height - FOOTER_HEIGHT + 1
            val maxWidth = (columnWidth()).coerceAtMost(width - 20)
            for (update in orderedUpdateNotices()) {
                if (noticeY + font.lineHeight > height - 26 - 2) break
                guiGraphics.drawCenteredString(
                    font,
                    Component.literal(font.ellipsize(updateNoticeText(update).string, maxWidth)),
                    centerX,
                    noticeY,
                    COLOR_NOTICE,
                )
                noticeY += LINE_HEIGHT
            }
        }
    }

    //? if >=1.21.9 {
    /*private fun shifted(e: net.minecraft.client.input.MouseButtonEvent) =
        net.minecraft.client.input.MouseButtonEvent(e.x(), e.y() - TITLE_BAND, e.buttonInfo())

    override fun mouseClicked(event: net.minecraft.client.input.MouseButtonEvent, doubleClick: Boolean): Boolean =
        super.mouseClicked(shifted(event), doubleClick)

    override fun mouseReleased(event: net.minecraft.client.input.MouseButtonEvent): Boolean =
        super.mouseReleased(shifted(event))

    override fun mouseDragged(event: net.minecraft.client.input.MouseButtonEvent, dragX: Double, dragY: Double): Boolean =
        super.mouseDragged(shifted(event), dragX, dragY)
    *///?} else {
    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean =
        super.mouseClicked(mouseX, mouseY - TITLE_BAND, button)

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean =
        super.mouseReleased(mouseX, mouseY - TITLE_BAND, button)

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean =
        super.mouseDragged(mouseX, mouseY - TITLE_BAND, button, dragX, dragY)
    //?}

    //? if >=1.20.2 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean =
        super.mouseScrolled(mouseX, mouseY - TITLE_BAND, scrollX, scrollY)
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean =
        super.mouseScrolled(mouseX, mouseY - TITLE_BAND, scrollY)
    *///?}

    //? if >=1.21.9 {
    /*override fun keyPressed(event: net.minecraft.client.input.KeyEvent): Boolean {
        val bar = tabNavigationBar
        if (bar != null && !loading && bar.keyPressed(event)) return true
        return super.keyPressed(event)
    }
    *///?} else {
    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val bar = tabNavigationBar
        if (bar != null && !loading && bar.keyPressed(keyCode)) return true
        return super.keyPressed(keyCode, scanCode, modifiers)
    }
    //?}

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    override fun removed() {
        //? if >=1.13 && <1.16
        /*dev.permalan.compat.onFilesDropped(null)*/
        previewFavicon?.let {
            try {
                it.close()
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to release settings icon preview texture: {}", e.message)
            }
        }
        previewFavicon = null
        faviconSource = null
        updateListener?.close()
        updateListener = null
        super.removed()
    }

    // ---------------------------------------------------------------------------------------------
    // Tabs
    // ---------------------------------------------------------------------------------------------

    private fun buildAccessTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val rows = mutableListOf<List<Cell>>()

        val onlineBtn = choiceBuilder<Boolean>({ allowNonPremium ->
            Component.translatable(
                if (allowNonPremium) "permalan.settings.online_mode.allow" else "permalan.settings.online_mode.disallow"
            )
        }, !draft.onlineMode, listOf(true, false))
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.online_mode"),
            ) { _, allowNonPremium ->
                draft = draft.copy(onlineMode = !allowNonPremium)
            }
        onlineBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.online_mode")))
        onlineBtn.active = canEdit
        rows.add(listOf(Cell(onlineBtn, 1)))

        // Non-premium warning, wrapped to the column width (never overflows the screen).
        val warning = DrawWidget(columnWidth, WARNING_HEIGHT) { g, x, y, w, _ ->
            if (!draft.onlineMode) {
                warningLabel.get(onlineModeWarning, COLOR_WARN, w) {
                    dev.hopline.compat.multiLineLabel(font, w, 2, colored(onlineModeWarning, COLOR_WARN))
                }.drawCentered(g, x + w / 2, y, LINE_HEIGHT)
            }
        }
        rows.add(listOf(Cell(warning, 1)))

        val whitelistBtn = yesNoBuilder(draft.whitelistEnabled)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.whitelist"),
            ) { _, enabled ->
                draft = draft.copy(whitelistEnabled = enabled)
            }
        whitelistBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.whitelist")))
        whitelistBtn.active = canEdit
        rows.add(listOf(Cell(whitelistBtn, 1)))

        val editWhitelistBtn = Button.builder(Component.translatable("permalan.settings.whitelist.edit")) {
            Minecraft.getInstance().show(
                NameListScreen(
                    parent = this,
                    backend = backend,
                    cloudId = cloudId,
                    server = server,
                    editable = editable && !saving,
                    kind = NameListScreen.ListKind.WHITELIST,
                    initialNames = draft.whitelist,
                ) { updated ->
                    draft = draft.copy(whitelist = updated)
                }
            )
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        editWhitelistBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.whitelist.edit")))
        editWhitelistBtn.active = !saving
        rows.add(listOf(Cell(editWhitelistBtn, 1)))

        val passwordsBtn = yesNoBuilder(draft.passwordsEnabled)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.passwords"),
            ) { _, enabled ->
                draft = draft.copy(passwordsEnabled = enabled)
            }
        passwordsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.passwords")))
        passwordsBtn.active = canEdit
        rows.add(listOf(Cell(passwordsBtn, 1)))

        // The players with a password are in the game that hosts.
        if (editable && server != null) {
            val resetPasswordsBtn = Button.builder(Component.translatable("permalan.settings.passwords_reset")) {
                dev.hopline.client.settings.HoplineSettings.openPasswords(this)
            }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
            resetPasswordsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.passwords_reset")))
            resetPasswordsBtn.active = !saving
            rows.add(listOf(Cell(resetPasswordsBtn, 1)))
        }

        return SettingsTab("permalan.settings.tab.access", 1, rows, topOffset)
    }

    private fun buildGameTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val rows = mutableListOf<List<Cell>>()

        val difficultyBtn = choiceBuilder<String>({ diff ->
            Component.translatable("permalan.settings.difficulty.$diff")
        }, draft.difficulty, WorldSettingsStore.VALID_DIFFICULTIES)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.difficulty"),
            ) { _, diff ->
                draft = draft.copy(difficulty = diff)
            }
        difficultyBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.difficulty")))
        difficultyBtn.active = canEdit
        rows.add(listOf(Cell(difficultyBtn, 1)))

        val gameModeBtn = choiceBuilder<String>({ mode ->
            Component.translatable("permalan.settings.gamemode.$mode")
        }, draft.defaultGameMode, WorldSettingsStore.VALID_GAME_MODES)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.gamemode"),
            ) { _, mode ->
                draft = draft.copy(defaultGameMode = mode)
            }
        gameModeBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.gamemode")))
        gameModeBtn.active = canEdit
        rows.add(listOf(Cell(gameModeBtn, 1)))

        val pvpBtn = yesNoBuilder(draft.pvp)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.pvp"),
            ) { _, pvp ->
                draft = draft.copy(pvp = pvp)
            }
        pvpBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.pvp")))
        pvpBtn.active = canEdit
        rows.add(listOf(Cell(pvpBtn, 1)))

        // Read-only players may look too: it explains why a mod is or isn't asked for.
        val ignoredModsBtn = Button.builder(
            Component.translatable("permalan.settings.ignored_mods.button", draft.ignoredMods.size),
        ) {
            Minecraft.getInstance().show(
                IgnoredModsScreen(this, backend, cloudId, draft.ignoredMods, canEdit && LocalAccess.may(Permission.MODS)) { ids ->
                    draft = draft.copy(ignoredMods = WorldSettingsStore.normalizeModIds(ids))
                },
            )
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        ignoredModsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.ignored_mods.tooltip")))
        rows.add(listOf(Cell(ignoredModsBtn, 1)))

        val worldModsBtn = Button.builder(Component.translatable("permalan.world_mods.button")) {
            val cloud = backend
            val id = cloudId
            if (cloud != null && id != null) Minecraft.getInstance().show(WorldModsScreen(this, cloud, id))
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        worldModsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.world_mods.tooltip")))
        worldModsBtn.active = canEdit
        rows.add(listOf(Cell(worldModsBtn, 1)))

        return SettingsTab("permalan.settings.tab.game", 1, rows, topOffset)
    }

    private fun buildPermissionsTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val rows = mutableListOf<List<Cell>>()

        val creator = cloudId?.let { WorldAuthority.local.current(it) }?.creator?.name
        val creatorText = font.ellipsize(
            (if (creator == null) Component.translatable("permalan.perms.no_creator")
            else Component.translatable("permalan.perms.creator", creator)).string,
            columnWidth,
        )
        val creatorLine = DrawWidget(columnWidth, LINE_HEIGHT) { g, x, y, w, _ ->
            g.drawString(font, creatorText, x + (w - font.width(creatorText)) / 2, y, COLOR_MUTED, false)
        }
        rows.add(listOf(Cell(creatorLine, 1)))

        val playersBtn = Button.builder(Component.translatable("permalan.perms.open")) {
            if (backend != null && cloudId != null) {
                Minecraft.getInstance().show(PlayerPermissionsScreen(this, LocalAccess.World(backend, cloudId, server)))
            }
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        playersBtn.setTooltip(Tooltip.create(Component.translatable("permalan.perms.open.tooltip")))
        playersBtn.active = backend != null && cloudId != null && !saving
        rows.add(listOf(Cell(playersBtn, 1)))

        val commandsBtn = yesNoBuilder(draft.commandsForPlayers)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.commands"),
            ) { _, allowed ->
                draft = draft.copy(commandsForPlayers = allowed)
            }
        commandsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.commands")))
        commandsBtn.active = canEdit
        rows.add(listOf(Cell(commandsBtn, 1)))

        val guestCopiesBtn = yesNoBuilder(draft.guestCopies)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.guest_copies"),
            ) { _, enabled ->
                draft = draft.copy(guestCopies = enabled)
            }
        guestCopiesBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.guest_copies")))
        guestCopiesBtn.active = canEdit && LocalAccess.mayActAsCreator()
        rows.add(listOf(Cell(guestCopiesBtn, 1)))

        return SettingsTab("permalan.settings.tab.permissions", 1, rows, topOffset)
    }

    private fun buildSkinsTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val rows = mutableListOf<List<Cell>>()

        val skinsBtn = yesNoBuilder(draft.skinsEnabled)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.skins"),
            ) { _, enabled ->
                draft = draft.copy(skinsEnabled = enabled)
            }
        skinsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.skins")))
        skinsBtn.active = canEdit
        rows.add(listOf(Cell(skinsBtn, 1)))

        val autoSkinsBtn = yesNoBuilder(draft.autoSkins)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.auto_skins"),
            ) { _, enabled ->
                draft = draft.copy(autoSkins = enabled)
            }
        autoSkinsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.auto_skins")))
        autoSkinsBtn.active = canEdit
        rows.add(listOf(Cell(autoSkinsBtn, 1)))

        val skinCommandsBtn = yesNoBuilder(draft.customSkinCommands)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.skin_commands"),
            ) { _, allowed ->
                draft = draft.copy(customSkinCommands = allowed)
            }
        skinCommandsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.skin_commands")))
        skinCommandsBtn.active = canEdit
        rows.add(listOf(Cell(skinCommandsBtn, 1)))

        return SettingsTab("permalan.settings.tab.skins", 1, rows, topOffset)
    }

    private fun buildCloudTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val rows = mutableListOf<List<Cell>>()

        val intervalBtn = choiceBuilder<Int>({ minutes ->
            Component.translatable("permalan.settings.upload_interval.value", minutes)
        }, draft.uploadIntervalMinutes, WorldSettingsStore.VALID_UPLOAD_INTERVALS)
            .create(
                0,
                0,
                columnWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.settings.upload_interval"),
            ) { _, minutes ->
                draft = draft.copy(uploadIntervalMinutes = minutes)
            }
        intervalBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.upload_interval")))
        intervalBtn.active = canEdit
        rows.add(listOf(Cell(intervalBtn, 1)))

        val priorityHostsBtn = Button.builder(Component.translatable("permalan.settings.priority_hosts")) {
            Minecraft.getInstance().show(
                NameListScreen(
                    parent = this,
                    backend = backend,
                    cloudId = cloudId,
                    server = server,
                    editable = editable && !saving,
                    kind = NameListScreen.ListKind.PRIORITY_HOSTS,
                    initialNames = draft.priorityHosts,
                ) { updated ->
                    draft = draft.copy(priorityHosts = updated)
                }
            )
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        priorityHostsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.priority_hosts")))
        priorityHostsBtn.active = !saving
        rows.add(listOf(Cell(priorityHostsBtn, 1)))

        val striped = backend as? dev.permalan.cloud.StripedBackend
        val cloudsBtn = Button.builder(Component.translatable("permalan.settings.clouds")) {
            val id = cloudId ?: return@builder
            val stripedBackend = striped ?: return@builder
            Minecraft.getInstance().show(
                CloudsScreen(
                    parent = this,
                    striped = stripedBackend,
                    cloudId = id,
                    // The setup wizards only use the level id to bind an account; here they never do.
                    levelId = "",
                    mainAccountId = dev.permalan.client.PermaLanClient.store.accountForCloud(id),
                    editable = editable && !saving && LocalAccess.mayActAsCreator(),
                )
            )
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        cloudsBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.clouds")))
        cloudsBtn.active = striped != null && cloudId != null && !saving
        rows.add(listOf(Cell(cloudsBtn, 1)))

        // A Google Drive one-click world carries the owner's refresh token in every invite: revoking it
        // at Google makes all old invites stop working, then the owner signs in again for new ones.
        val gdriveAccount = cloudId?.let { id ->
            PermaLanClient.store.accountForCloud(id)?.let { PermaLanClient.store.account(it) }
        }?.takeIf { it.provider == "gdrive" }
        if (canEdit && gdriveAccount != null && LocalAccess.mayActAsCreator()) {
            val revokeBtn = Button.builder(Component.translatable("permalan.settings.revoke_invites")) {
                confirmRevokeInvites(gdriveAccount)
            }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
            revokeBtn.active = canEdit
            rows.add(listOf(Cell(revokeBtn, 1)))
        }

        // Update check: a PC-wide setting (stored in <gameDir>/hopline/update-check.json), not part of the world's settings.
        val forcedOff = System.getProperty(UpdateChecker.ENABLED_PROPERTY) == "false"
        val checkUpdatesBtn = Button.builder(updateCheckLabel()) {
            UpdateChecker.setEnabled(!UpdateChecker.isEnabled())
            rebuildWidgets()
        }.bounds(0, 0, columnWidth, BUTTON_HEIGHT).build()
        // When the launch flag forces the check off, the greyed-out button says why.
        checkUpdatesBtn.setTooltip(
            Tooltip.create(
                Component.translatable(
                    if (forcedOff) "permalan.update.check.forced_off" else "hopline.update.check.tooltip",
                ),
            ),
        )
        checkUpdatesBtn.active = !forcedOff && !saving
        rows.add(listOf(Cell(checkUpdatesBtn, 1)))

        // The note wraps and its row grows with it instead of ellipsizing.
        val checkUpdatesNoteLines = font.wrapLines(Component.translatable("permalan.update.check.global"), columnWidth)
        val checkUpdatesNoteStep = font.lineHeight + 2
        val checkUpdatesNote = DrawWidget(columnWidth, checkUpdatesNoteLines.size * checkUpdatesNoteStep) { g, x, y, _, _ ->
            var lineY = y
            for (line in checkUpdatesNoteLines) {
                g.drawString(font, line, x, lineY, COLOR_MUTED, false)
                lineY += checkUpdatesNoteStep
            }
        }
        rows.add(listOf(Cell(checkUpdatesNote, 1)))

        return SettingsTab("permalan.settings.tab.cloud", 1, rows, topOffset)
    }

    // ---------------------------------------------------------------------------------------------
    // Revoke invite access (Google Drive one-click worlds)
    // ---------------------------------------------------------------------------------------------

    private fun confirmRevokeInvites(account: CloudAccount) {
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    mc.show(this)
                    if (confirmed) revokeAndSignIn(account)
                },
                Component.translatable("permalan.settings.revoke_confirm.title"),
                Component.translatable("permalan.settings.revoke_confirm.body"),
                Component.translatable("permalan.settings.revoke"),
                Component.translatable("gui.cancel"),
            )
        )
    }

    /** Revokes the Drive refresh token off the render thread, then opens sign-in to get a new one. */
    private fun revokeAndSignIn(account: CloudAccount) {
        val mc = Minecraft.getInstance()
        Thread({
            val outcome = try {
                Result.success(revokeGoogleToken(account.refreshToken))
            } catch (e: Exception) {
                Result.failure(e)
            }
            mc.execute {
                if (mc.currentScreen !== this@WorldSettingsScreen) return@execute
                val error = outcome.exceptionOrNull()
                if (error != null || outcome.getOrNull() != true) {
                    // Only the failure kind is logged: the token and the request body never are.
                    PermaLan.LOG.warn(
                        "Google Drive token revoke failed: {}",
                        error?.javaClass?.simpleName ?: "not confirmed",
                    )
                    val reason: Component = if (error != null) {
                        Component.literal(error.message ?: error.javaClass.simpleName)
                    } else {
                        Component.translatable("permalan.settings.revoke_failed_http")
                    }
                    updateStatus(Component.translatable("permalan.settings.revoke_failed", reason), COLOR_ERROR)
                    return@execute
                }
                openRevokeSignIn(account)
            }
        }, "PermaLAN-DriveRevoke").apply { isDaemon = true }.start()
    }

    /** Opens the one-click Google sign-in; only a new token for the same Drive root replaces this world's account. */
    private fun openRevokeSignIn(account: CloudAccount) {
        val store = PermaLanClient.store
        val levelId = cloudId?.let { store.bindingForCloud(it)?.levelId } ?: ""
        Minecraft.getInstance().show(
            GoogleDriveOneClickScreen(
                parentScreen = this,
                levelId = levelId,
                store = store,
                onConnected = { newAccount ->
                    if (newAccount.appKey == account.appKey) {
                        // Same Google account: store.addAccount already updated that account's token.
                        // An open session of this world still holds the revoked token: point it at the new one.
                        dev.permalan.cloud.gdrive.DriveTokenSource.replaceRefreshToken(account.refreshToken, newAccount.refreshToken)
                        statusMessage = Component.translatable("permalan.settings.revoke_done")
                        statusColor = HoplineUi.SUCCESS
                        Minecraft.getInstance().show(this@WorldSettingsScreen)
                    } else {
                        // Never bind the world to it; ask to try again with the account that holds the world.
                        showRevokeWrongAccount(account)
                    }
                },
            )
        )
    }

    private fun showRevokeWrongAccount(account: CloudAccount) {
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { retry ->
                    if (retry) {
                        openRevokeSignIn(account)
                    } else {
                        mc.show(this@WorldSettingsScreen)
                    }
                },
                Component.translatable("permalan.settings.revoke_wrong_title"),
                Component.translatable("permalan.settings.revoke_wrong_account"),
                Component.translatable("permalan.settings.revoke_retry"),
                Component.translatable("gui.cancel"),
            )
        )
    }

    private fun updateCheckLabel(): Component =
        Component.translatable("hopline.update.check").append(
            Component.translatable(if (UpdateChecker.isEnabled()) "permalan.update.on" else "permalan.update.off"),
        )

    private fun buildAppearanceTab(columnWidth: Int, canEdit: Boolean, topOffset: Int): Tab {
        val columns = 3
        val colW = ((columnWidth - 2 * COLUMN_GAP) / columns).coerceAtLeast(40)
        val editW = 2 * colW + COLUMN_GAP
        val rows = mutableListOf<List<Cell>>()

        // Live preview styled like a server-list entry
        val preview = DrawWidget(columnWidth, PREVIEW_HEIGHT) { g, x, y, w, h ->
            drawPreview(g, x, y, w, h)
        }
        rows.add(listOf(Cell(preview, columns)))

        val motd1Edit = EditBox(font, 0, 0, editW, BUTTON_HEIGHT, Component.translatable("permalan.settings.appearance.motd1"))
        motd1Edit.setMaxLength(MOTD_MAX_RAW)
        motd1Edit.setValue(draft.motdLine1)
        motd1Edit.setResponder { value -> draft = draft.copy(motdLine1 = value) }
        motd1Edit.setEditable(canEdit)
        motd1Edit.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.motd")))
        rows.add(listOf(Cell(motd1Edit, 2), Cell(motdCounterWidget(colW) { draft.motdLine1 }, 1)))

        val motd2Edit = EditBox(font, 0, 0, editW, BUTTON_HEIGHT, Component.translatable("permalan.settings.appearance.motd2"))
        motd2Edit.setMaxLength(MOTD_MAX_RAW)
        motd2Edit.setValue(draft.motdLine2)
        motd2Edit.setResponder { value -> draft = draft.copy(motdLine2 = value) }
        motd2Edit.setEditable(canEdit)
        motd2Edit.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.motd")))
        rows.add(listOf(Cell(motd2Edit, 2), Cell(motdCounterWidget(colW) { draft.motdLine2 }, 1)))

        val help = MultiLineTextWidget(0, 0, colored(Component.translatable("permalan.settings.appearance.help"), COLOR_MUTED), font)
            .setMaxWidth(columnWidth)
        rows.add(listOf(Cell(help, columns)))

        val chooseIconBtn = Button.builder(Component.translatable("permalan.settings.appearance.choose_icon")) {
            startIconPickDialog()
        }.bounds(0, 0, colW, BUTTON_HEIGHT).build()
        chooseIconBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.appearance.choose_icon")))
        chooseIconBtn.active = canEdit && !iconBusy

        val worldIconBtn = Button.builder(Component.translatable("permalan.settings.appearance.use_world_icon")) {
            startLoadWorldIcon()
        }.bounds(0, 0, colW, BUTTON_HEIGHT).build()
        worldIconBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.appearance.use_world_icon")))
        worldIconBtn.active = canEdit && !iconBusy && server != null

        val removeIconBtn = Button.builder(Component.translatable("permalan.settings.appearance.remove_icon")) {
            pendingIcon = null
            iconCleared = true
        }.bounds(0, 0, colW, BUTTON_HEIGHT).build()
        removeIconBtn.setTooltip(Tooltip.create(Component.translatable("permalan.settings.tooltip.appearance.remove_icon")))
        removeIconBtn.active = canEdit && hasCustomIcon()

        rows.add(listOf(Cell(chooseIconBtn, 1), Cell(worldIconBtn, 1), Cell(removeIconBtn, 1)))

        return SettingsTab("permalan.settings.tab.appearance", columns, rows, topOffset)
    }

    /**
     * A button that goes through [values]. Before Minecraft 1.21.11 the builder looks up where [initial] is only
     * in the values it already has: set the other way round, the first click starts from the first value and
     * can leave the button as it was.
     */
    private fun <T : Any> choiceBuilder(label: (T) -> Component, initial: T, values: List<T>): CycleButton.Builder<T> {
        val builder = cycleBuilder(label, initial).withValues(values)
        //? if <1.21.11
        builder.withInitialValue(initial)
        return builder
    }

    private fun yesNoBuilder(initial: Boolean): CycleButton.Builder<Boolean> =
        choiceBuilder<Boolean>({ value ->
            Component.translatable(if (value) "permalan.settings.yes" else "permalan.settings.no")
        }, initial, listOf(true, false))

    private fun motdCounterWidget(width: Int, text: () -> String): DrawWidget =
        DrawWidget(width, BUTTON_HEIGHT) { g, x, y, w, _ ->
            val len = ServerAppearance.visibleLength(text())
            val max = ServerAppearance.MAX_MOTD_VISIBLE
            val label = Component.translatable("permalan.settings.appearance.counter", len, max)
            val color = if (len > max) COLOR_ERROR else COLOR_MUTED
            g.drawString(font, label, x + w - font.width(label), y + (BUTTON_HEIGHT - font.lineHeight) / 2 + 1, color, false)
        }

    private fun hasCustomIcon(): Boolean =
        pendingIcon != null || (!iconCleared && (draft.iconHash != null || storedIconBytes != null))

    private fun currentPreviewIcon(): ByteArray? =
        pendingIcon ?: if (iconCleared) null else storedIconBytes

    private fun previewWorldName(): String =
        server?.worldData?.levelName?.takeIf { it.isNotBlank() }
            ?: Component.translatable("permalan.settings.appearance.default_world_name").getString()

    private fun previewIconLocation(): ResourceLocation {
        val mc = Minecraft.getInstance()
        val favicon = previewFavicon ?: FaviconTexture.forServer(mc.textureManager, PREVIEW_FAVICON_KEY)
            .also { previewFavicon = it }
        val bytes = currentPreviewIcon()
        if (bytes !== faviconSource) {
            faviconSource = bytes
            if (bytes == null) {
                favicon.clear()
            } else {
                try {
                    favicon.upload(NativeImage.read(java.io.ByteArrayInputStream(bytes)))
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to decode settings icon preview: {}", e.message)
                    favicon.clear()
                }
            }
        }
        return favicon.textureLocation()
    }

    private fun drawPreview(g: GuiGraphics, x: Int, y: Int, w: Int, h: Int) {
        g.fill(x, y, x + w, y + h, PREVIEW_BACKGROUND)
        val border = COLOR_BORDER
        g.fill(x, y, x + w, y + 1, border)
        g.fill(x, y + h - 1, x + w, y + h, border)
        g.fill(x, y, x + 1, y + h, border)
        g.fill(x + w - 1, y, x + w, y + h, border)

        val iconX = x + 4
        val iconY = y + (h - 32) / 2
        g.blitTexture(previewIconLocation(), iconX, iconY, 0.0f, 0.0f, 32, 32, 32, 32, 32, 32)

        val textX = x + 4 + 32 + 3
        val maxTextWidth = (x + w - 5 - textX).coerceAtLeast(24)

        val name = previewWorldName()
        if (name.isNotEmpty()) {
            previewName.firstLine(name, maxTextWidth)?.let {
                g.drawString(font, it, textX, y + 4, COLOR_NAME, false)
            }
        }
        if (draft.motdLine1.isNotEmpty()) {
            previewMotd1.firstLine(draft.motdLine1, maxTextWidth)?.let {
                g.drawString(font, it, textX, y + 14, COLOR_MOTD, false)
            }
        }
        if (draft.motdLine2.isNotEmpty()) {
            previewMotd2.firstLine(draft.motdLine2, maxTextWidth)?.let {
                g.drawString(font, it, textX, y + 24, COLOR_MOTD, false)
            }
        }
    }

    // The preview is drawn every frame; wrapping (and MOTD colour parsing) only redone when the text or width changes.
    private val previewName = PreviewLine { Component.literal(it) }
    private val previewMotd1 = PreviewLine(ServerAppearance::formatMotd)
    private val previewMotd2 = PreviewLine(ServerAppearance::formatMotd)

    /** The first wrapped line of a preview text, cached until the text or the width changes. */
    private inner class PreviewLine(private val toComponent: (String) -> Component) {
        private var text: String? = null
        private var width = -1
        private var line: net.minecraft.util.FormattedCharSequence? = null

        fun firstLine(newText: String, newWidth: Int): net.minecraft.util.FormattedCharSequence? {
            if (newText != text || newWidth != width) {
                text = newText
                width = newWidth
                line = font.split(toComponent(newText), newWidth).firstOrNull()
            }
            return line
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Icon actions
    // ---------------------------------------------------------------------------------------------

    private fun startIconPickDialog() {
        if (saving || iconBusy) return
        //? if >=26.3 {
        /*// 26.3 dropped tinyfd; SDL3's own dialog replaces it. Dropping an image onto the window also works.
        openSdlIconDialog()
        *///?} else if >=1.13 && <1.15 {
        /*// Minecraft 1.14 ships no library for the system's dialogs.
        val dialogTitle = Component.translatable("permalan.settings.appearance.choose_icon_title")
        Minecraft.getInstance().show(dev.permalan.compat.legacy.ImageFileScreen(this, dialogTitle) { path -> runIconJob { path } })
        *///?} else {
        val dialogTitle = Component.translatable("permalan.settings.appearance.choose_icon_title").getString()
        val filterDesc = Component.translatable("permalan.settings.appearance.images_filter").getString()
        updateStatus(Component.translatable("permalan.settings.appearance.choosing"), COLOR_INFO)
        runIconJob {
            val path = dev.permalan.compat.chooseImageFile(dialogTitle, filterDesc)
            if (path.isNullOrBlank()) null else Paths.get(path)
        }
        //?}
    }

    //? if >=26.3 {
    /*// Opens SDL3's native "open file" dialog. It must start on the main thread; SDL may call back
    // on another thread, so the result is handed to the main thread before it is used. The filter
    // strings and the callback must outlive the dialog, so they are freed after the callback.
    private fun openSdlIconDialog() {
        val mc = Minecraft.getInstance()
        val filterDesc = Component.translatable("permalan.settings.appearance.images_filter").getString()
        val name = org.lwjgl.system.MemoryUtil.memUTF8(filterDesc)
        val pattern = org.lwjgl.system.MemoryUtil.memUTF8("png;jpg;jpeg")
        val filters = org.lwjgl.sdl.SDL_DialogFileFilter.calloc(1)
        filters[0].name(name).pattern(pattern)
        var callback: org.lwjgl.sdl.SDL_DialogFileCallback? = null
        callback = org.lwjgl.sdl.SDL_DialogFileCallback.create { _, fileList, _ ->
            // fileList == 0: the dialog failed; first entry == 0: the user cancelled.
            val failed = fileList == 0L
            val first = if (failed) 0L else org.lwjgl.system.MemoryUtil.memGetAddress(fileList)
            val chosen = if (first == 0L) null else org.lwjgl.system.MemoryUtil.memUTF8(first)
            val toFree = callback
            mc.execute {
                filters.free()
                org.lwjgl.system.MemoryUtil.memFree(name)
                org.lwjgl.system.MemoryUtil.memFree(pattern)
                toFree?.free()
                iconBusy = false
                if (mc.currentScreen !== this) return@execute
                when {
                    failed -> updateStatus(Component.translatable("permalan.settings.appearance.drop_hint"), COLOR_INFO)
                    chosen.isNullOrBlank() -> updateStatus(null, COLOR_INFO)
                    else -> runIconJob { Paths.get(chosen) }
                }
            }
        }
        iconBusy = true
        updateStatus(Component.translatable("permalan.settings.appearance.choosing"), COLOR_INFO)
        org.lwjgl.sdl.SDLDialog.SDL_ShowOpenFileDialog(callback, 0L, mc.window.handle(), filters, null as CharSequence?, false)
    }
    *///?}

    /** An image dropped onto the window becomes the server-list icon. */
    /*? if >=1.16 || <1.13 {*/override/*?} else {*//*private*//*?}*/ fun onFilesDrop(paths: List<Path>) {
        val path = paths.firstOrNull() ?: return
        if (!editable || saving || iconBusy || backend == null || cloudId == null) return
        runIconJob { path }
    }

    /** Reads the image [choose] returns (off the render thread) and makes it the pending icon. */
    private fun runIconJob(choose: () -> Path?) {
        iconBusy = true
        val mc = Minecraft.getInstance()
        Thread({
            var newIcon: ByteArray? = null
            var resultStatus: Component? = null
            var resultColor: Int = COLOR_INFO
            try {
                val path = choose()
                if (path != null) {
                    val bytes = Files.readAllBytes(path)
                    newIcon = ServerAppearance.normalizeIcon(bytes)
                    resultStatus = Component.translatable("permalan.settings.appearance.icon_ok")
                }
            } catch (e: IllegalArgumentException) {
                resultStatus = Component.translatable(
                    "permalan.settings.appearance.icon_failed",
                    e.message ?: e.javaClass.simpleName,
                )
                resultColor = COLOR_ERROR
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to use the chosen icon file: {}", e.message)
                resultStatus = Component.translatable(
                    "permalan.settings.appearance.icon_failed",
                    e.message ?: e.javaClass.simpleName,
                )
                resultColor = COLOR_ERROR
            }
            mc.execute {
                if (mc.currentScreen !== this) return@execute
                iconBusy = false
                if (newIcon != null) {
                    pendingIcon = newIcon
                    iconCleared = false
                }
                updateStatus(resultStatus, resultColor)
            }
        }, "PermaLAN-Icon-Pick").apply { isDaemon = true }.start()
    }

    private fun startLoadWorldIcon() {
        val srv = server ?: return
        if (saving || iconBusy || !editable) return
        iconBusy = true
        val iconPath: Path? = try {
            //? if >=1.19 {
            srv.getWorldPath(LevelResource.ICON_FILE)
            //?} else
            /*dev.permalan.compat.worldIconFile(srv)*/
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to resolve world icon path: {}", e.message)
            null
        }
        updateStatus(Component.translatable("permalan.settings.appearance.world_icon_loading"), COLOR_INFO)
        val mc = Minecraft.getInstance()
        Thread({
            var newIcon: ByteArray? = null
            var resultStatus: Component? = null
            var resultColor: Int = COLOR_INFO
            try {
                if (iconPath == null || !Files.isRegularFile(iconPath)) {
                    resultStatus = Component.translatable("permalan.settings.appearance.world_icon_missing")
                    resultColor = COLOR_WARN
                } else {
                    newIcon = ServerAppearance.normalizeIcon(Files.readAllBytes(iconPath))
                    resultStatus = Component.translatable("permalan.settings.appearance.icon_ok")
                }
            } catch (e: IllegalArgumentException) {
                resultStatus = Component.translatable(
                    "permalan.settings.appearance.icon_failed",
                    e.message ?: e.javaClass.simpleName,
                )
                resultColor = COLOR_ERROR
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to read world icon: {}", e.message)
                resultStatus = Component.translatable(
                    "permalan.settings.appearance.icon_failed",
                    e.message ?: e.javaClass.simpleName,
                )
                resultColor = COLOR_ERROR
            }
            mc.execute {
                if (mc.currentScreen !== this) return@execute
                iconBusy = false
                if (newIcon != null) {
                    pendingIcon = newIcon
                    iconCleared = false
                }
                updateStatus(resultStatus, resultColor)
            }
        }, "PermaLAN-Icon-World").apply { isDaemon = true }.start()
    }

    private fun updateStatus(message: Component?, color: Int) {
        statusMessage = message
        statusColor = color
        rebuildWidgets()
    }

    // ---------------------------------------------------------------------------------------------
    // Async load / save
    // ---------------------------------------------------------------------------------------------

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
            threadName = "PermaLAN-Settings-Load",
            failureLog = "Failed to load world settings: {}",
            onRead = { settings -> cacheSettings(id, settings) },
            onLoaded = { settings, etag ->
                draft = settings
                loadedEtag = etag
                pendingIcon = null
                iconCleared = false
                storedIconBytes = null
                loading = false
                rebuildWidgets()
                loadStoredIcon(settings)
            },
            onFailed = { e ->
                loading = false
                statusMessage = SettingsSync.loadFailed(e)
                statusColor = COLOR_ERROR
                rebuildWidgets()
            },
        )
    }

    /** Loads the stored world icon bytes for the live preview (may download once). Never blocks the render thread. */
    private fun loadStoredIcon(settings: WorldSettings) {
        val b = backend ?: return
        val id = cloudId ?: return
        val hash = settings.iconHash ?: return
        val mc = Minecraft.getInstance()
        val gameDir = mc.gameDirectory.toPath()
        Thread({
            val bytes = try {
                ServerAppearance.iconFor(b, id, hash, gameDir)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Failed to load world icon: {}", e.message)
                null
            }
            mc.execute {
                if (mc.currentScreen !== this) return@execute
                if (draft.iconHash == hash && pendingIcon == null && !iconCleared) {
                    storedIconBytes = bytes
                }
            }
        }, "PermaLAN-Icon-Load").apply { isDaemon = true }.start()
    }

    private fun startAsyncSave() {
        val b = backend ?: return
        val id = cloudId ?: return
        if (!editable || saving) return

        if (ServerAppearance.visibleLength(draft.motdLine1) > ServerAppearance.MAX_MOTD_VISIBLE) {
            statusMessage = Component.translatable("permalan.settings.appearance.too_long", 1)
            statusColor = COLOR_ERROR
            rebuildWidgets()
            return
        }
        if (ServerAppearance.visibleLength(draft.motdLine2) > ServerAppearance.MAX_MOTD_VISIBLE) {
            statusMessage = Component.translatable("permalan.settings.appearance.too_long", 2)
            statusColor = COLOR_ERROR
            rebuildWidgets()
            return
        }

        saving = true
        statusMessage = Component.translatable("permalan.settings.saving")
        statusColor = COLOR_INFO
        rebuildWidgets()

        val toSaveBase = WorldSettingsStore.normalize(draft)
        val iconToUpload = pendingIcon
        val clearIcon = iconCleared
        val expectedEtag = loadedEtag
        var uploaded: ByteArray? = null

        SettingsSync.save(
            screen = this,
            backend = b,
            cloudId = id,
            server = server,
            expectedEtag = { expectedEtag },
            threadName = "PermaLAN-Settings-Save",
            failureLog = "Failed to save world settings: {}",
            prepare = {
                var toSave = toSaveBase
                if (iconToUpload != null) {
                    val hash = ServerAppearance.uploadIcon(b, id, iconToUpload)
                    toSave = toSave.copy(iconHash = hash)
                    uploaded = iconToUpload
                } else if (clearIcon) {
                    toSave = toSave.copy(iconHash = null)
                }
                toSave
            },
            onStored = { stored -> cacheSettings(id, stored) },
            onApplied = { finalToSave, etag, unresolved ->
                saving = false
                draft = finalToSave
                loadedEtag = etag
                pendingIcon = null
                iconCleared = false
                if (uploaded != null) {
                    storedIconBytes = uploaded
                } else if (finalToSave.iconHash == null) {
                    storedIconBytes = null
                }
                if (unresolved.isNotEmpty()) {
                    statusMessage = Component.translatable(
                        "permalan.settings.whitelist.unresolved",
                        unresolved.joinToString(", "),
                    )
                    statusColor = COLOR_WARN
                    rebuildWidgets()
                } else {
                    Minecraft.getInstance().show(parent)
                }
            },
            onSaved = { finalToSave, etag ->
                saving = false
                draft = finalToSave
                loadedEtag = etag
                pendingIcon = null
                iconCleared = false
                if (uploaded != null) {
                    storedIconBytes = uploaded
                } else if (finalToSave.iconHash == null) {
                    storedIconBytes = null
                }
                Minecraft.getInstance().show(parent)
            },
            onConflict = { reloaded, newEtag ->
                draft = reloaded
                loadedEtag = newEtag
                saving = false
                storedIconBytes = null
                statusMessage = Component.translatable("permalan.settings.conflict")
                statusColor = COLOR_WARN
                rebuildWidgets()
                if (pendingIcon == null && !iconCleared) loadStoredIcon(reloaded)
            },
            onFailed = { e ->
                saving = false
                statusMessage = SettingsSync.saveFailed(e)
                statusColor = COLOR_ERROR
                rebuildWidgets()
            },
        )
    }

    private fun cacheSettings(cloudId: String?, settings: WorldSettings) {
        if (cloudId == null) return
        try {
            WorldSettingsStore.writeCache(Minecraft.getInstance().gameDirectory.toPath(), cloudId, settings)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to write world settings cache: {}", e.message)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Layout helpers
    // ---------------------------------------------------------------------------------------------

    private fun columnWidth(): Int = COLUMN_WIDTH.coerceAtMost(width - 20).coerceAtLeast(160)

    /** Widget-coordinate Y of the footer top (the footer occupies the bottom [FOOTER_HEIGHT] of the screen). */
    private fun contentBottom(): Int = height - TITLE_BAND - FOOTER_HEIGHT

    /** Usable height of the tab content area in widget coordinates. */
    private fun contentAreaHeight(): Int =
        (height - TITLE_BAND - FOOTER_HEIGHT - TAB_BAR_HEIGHT).coerceAtLeast(0)

    private class Cell(val widget: AbstractWidget, val span: Int)

    /** Passive widget that draws itself through a lambda (labels, counters, the server-list preview). */
    private class DrawWidget(
        width: Int,
        height: Int,
        private val drawer: (GuiGraphics, Int, Int, Int, Int) -> Unit,
    ) : DrawnWidget(0, 0, width, height, Component.empty()) {
        init {
            active = false
        }

        override fun renderWidget(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            drawer.invoke(guiGraphics, x, y, width, height)
        }

        override fun updateWidgetNarration(narrationElementOutput: NarrationElementOutput) {
        }
    }

    /**
     * A [GridLayoutTab] whose rows are laid out top-down under the tab bar instead of at vanilla's
     * fixed 16.7% vertical alignment. Row spacing shrinks on short windows so every tab fits at
     * 720p and 1080p GUI scales.
     */
    private inner class SettingsTab(
        titleKey: String,
        private val columns: Int,
        rows: List<List<Cell>>,
        private val topOffset: Int,
    ) :
        //? if >=26.4 {
        /*GridLayoutTab() {
        *///?} else
        GridLayoutTab(Component.translatable(titleKey)) {

        val title: Component = Component.translatable(titleKey)

        init {
            val available = contentAreaHeight() - topOffset
            val gaps = (rows.size - 1).coerceAtLeast(0)
            val base = rows.sumOf { row -> row.maxOfOrNull { it.widget.height } ?: 0 }
            val spacing = SPACING_CANDIDATES.firstOrNull { s -> base + gaps * s <= available } ?: 0
            layout.rowSpacing(spacing)
            if (columns > 1) layout.columnSpacing(COLUMN_GAP)
            for ((r, row) in rows.withIndex()) {
                var col = 0
                for (cell in row) {
                    layout.addChild(cell.widget, r, col, 1, cell.span)
                    col += cell.span
                }
            }
        }

        override fun doLayout(rectangle: ScreenRectangle) {
            layout.arrangeElements()
            layout.setX((width - layout.width) / 2)
            layout.setY(rectangle.top() + topOffset)
        }
    }

    // Wrapped once per text/width change instead of every frame.
    private val statusLabel = CachedLabel()
    private val warningLabel = CachedLabel()
    private val onlineModeWarning: Component = Component.translatable("permalan.settings.online_mode.warning")

    internal companion object {
        private const val COLUMN_WIDTH = 360
        private const val FOOTER_GAP = 8
        private const val COLUMN_GAP = 6
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val LINE_HEIGHT = 10
        private const val WARNING_HEIGHT = 20
        private const val PREVIEW_HEIGHT = 42
        private const val MOTD_MAX_RAW = 200
        const val TITLE_BAND = 20
        private const val TAB_BAR_HEIGHT = 24
        private const val FOOTER_HEIGHT = 50
        private const val TAB_TOP_OFFSET_EDITABLE = 6
        private const val TAB_TOP_OFFSET_READONLY = 16
        private const val PREVIEW_FAVICON_KEY = "permalan-settings-preview"
        private val SPACING_CANDIDATES = intArrayOf(8, 6, 4, 2, 0)
        private const val COLOR_TITLE = HoplineScreen.TEXT
        private const val COLOR_NAME = HoplineScreen.TEXT
        private const val COLOR_MOTD = -8355712 // 0xFF808080, the vanilla server-list MOTD gray
        private const val COLOR_MUTED = HoplineScreen.MUTED
        private const val COLOR_BORDER = 0xFF3A3A3A.toInt()
        private const val PREVIEW_BACKGROUND = 0x66000000
        private const val COLOR_INFO = HoplineScreen.TEXT
        private const val COLOR_WARN = HoplineUi.WARN
        private const val COLOR_ERROR = HoplineScreen.ERROR
        private const val COLOR_NOTICE = HoplineScreen.AMBER
    }
}
