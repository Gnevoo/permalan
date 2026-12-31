// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.setShown
import dev.hopline.compat.openLink
import dev.hopline.compat.chatMessage
import dev.hopline.compat.show
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.drawLeft
import dev.permalan.client.HostController
import dev.permalan.config.CloudAccount
import dev.permalan.config.PermaLanStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.FormattedCharSequence
import java.util.Locale

private const val COLUMN_WIDTH = 310
private const val HALF_WIDTH = 150
private const val BUTTON_HEIGHT = 20
private const val GIB_BYTES = 1024.0 * 1024.0 * 1024.0

fun finish(levelId: String) {
    val mc = Minecraft.getInstance()
    mc.show(null)
    mc.chatMessage(Component.translatable("permalan.enable.done", levelId))
    // Transition: the world leaves Singleplayer (hidden by WorldSelectionListMixin) and gets its entry
    // in the server list, which is where it is joined from from now on.
    if (dev.permalan.client.ServerListBridge.isPermanentWorld(levelId)) {
        dev.permalan.client.ServerListBridge.ensurePermanentEntries(mc)
        mc.chatMessage(Component.translatable("permalan.enable.moved", prettyWorldName(levelId)))
    }
    val server = mc.singleplayerServer ?: return
    dev.permalan.client.PermaLanClient.activateIdentitiesAfterEnable(server)
    if (server.isPublished) {
        // Published before we could record the port (or the record was lost): take it from the
        // server so the session gets its LAN/P2P transports and friends can actually join.
        dev.permalan.client.PermaLanClient.recordLanPortIfMissing(levelId, server.port)
        HostController.startFor(server, levelId)
    } else {
        // Enabled from inside a world that was never opened to LAN: open it now. The publish hook
        // (PermaLanClient.onLanOpened) records the port and starts hosting with transports/P2P.
        // Starting the session without a LAN port would publish a lease with no way to join.
        try {
            dev.hopline.compat.publishLan(server, server.defaultGameType, false, dev.hopline.util.GamePort.free())
        } catch (e: Exception) {
            dev.permalan.PermaLan.LOG.warn("Failed to open world '{}' to LAN after setup: {}", levelId, e.message)
            HostController.startFor(server, levelId)
        }
    }
}

class SetupIntroScreen(
    private val parent: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
) : WizardScreen(Component.translatable("permalan.setup.intro.title")) {

    private var bodyLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var risksLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var titleY: Int = 20
    private var bodyY: Int = 44
    private var riskBoxTop: Int = 100
    private var riskBoxHeight: Int = 40

    override fun init() {
        val lineHeight = font.lineHeight + 2
        bodyLabel = MultiLineLabel.create(font, colored(Component.translatable("permalan.setup.intro.body"), 0xFFFFFFFF.toInt()), COLUMN_WIDTH)
        risksLabel = MultiLineLabel.create(font, colored(Component.translatable("permalan.setup.intro.risks"), 0xFFFFFF55.toInt()), COLUMN_WIDTH - 12)

        val bodyHeight = bodyLabel.lineCount * lineHeight
        val risksTextHeight = risksLabel.lineCount * lineHeight
        riskBoxHeight = risksTextHeight + 12

        val totalHeight = 18 + bodyHeight + 12 + riskBoxHeight + 16 + BUTTON_HEIGHT
        titleY = maxOf(14, (height - totalHeight) / 2)
        bodyY = titleY + 20
        riskBoxTop = bodyY + bodyHeight + 10
        val buttonsY = riskBoxTop + riskBoxHeight + 14
        val left = width / 2 - COLUMN_WIDTH / 2

        addRenderableWidget(
            Button.builder(Component.translatable("permalan.setup.continue")) {
                Minecraft.getInstance().show(ProviderScreen(this, levelId, store))
            }.bounds(left, buttonsY, HALF_WIDTH, BUTTON_HEIGHT).build()
        )
        addRenderableWidget(
            Button.builder(Component.translatable("gui.cancel")) {
                onClose()
            }.bounds(left + HALF_WIDTH + 10, buttonsY, HALF_WIDTH, BUTTON_HEIGHT).build()
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val left = centerX - COLUMN_WIDTH / 2
        val lineHeight = font.lineHeight + 2

        guiGraphics.drawCenteredString(font, title, centerX, titleY, 0xFFFFFFFF.toInt())
        bodyLabel.drawLeft(guiGraphics, left, bodyY, lineHeight)

        guiGraphics.fill(left, riskBoxTop, left + COLUMN_WIDTH, riskBoxTop + riskBoxHeight, 0x60332200)
        guiGraphics.renderOutline(left, riskBoxTop, COLUMN_WIDTH, riskBoxHeight, 0x80FFFF55.toInt())
        risksLabel.drawLeft(guiGraphics, left + 6, riskBoxTop + 6, lineHeight)
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }
}

/** Card for an already connected cloud, drawn like [ProviderCard] with the worlds description wrapped below the title. */
class ConnectedCloudCard(
    x: Int,
    y: Int,
    width: Int,
    private val label: Component,
    private val worldCount: Component,
    private val worldsLine: Component,
    private val onClick: () -> Unit,
) : AbstractButton(x, y, width, layoutHeight(width, worldsLine), label) {

    companion object {
        private const val PAD_X = 6
        private const val TITLE_Y = 6
        private const val WORLDS_Y = 17
        private const val LINE_SPACING = 2
        private const val BOTTOM_PAD = 4

        /** Height the card needs at [width]: the title row, then the worlds description on as many lines as it wraps to. */
        fun layoutHeight(width: Int, worldsLine: Component): Int {
            val font = Minecraft.getInstance().font
            val lines = font.wrapLines(worldsLine, (width - 2 * PAD_X).coerceAtLeast(1)).size.coerceAtLeast(1)
            return WORLDS_Y + lines * (font.lineHeight + LINE_SPACING) + BOTTOM_PAD - LINE_SPACING
        }
    }

    private val wrappedWorlds: List<FormattedCharSequence> =
        Minecraft.getInstance().font.wrapLines(worldsLine, (width - 2 * PAD_X).coerceAtLeast(1))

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
        val bgColor = if (isHovered() || isFocused()) 0xC0303A48.toInt() else 0xA0101418.toInt()
        g.fill(x, y, x + width, y + height, bgColor)

        val outlineColor = if (isHovered() || isFocused()) 0xFFFFFFFF.toInt() else 0xFF505860.toInt()
        g.renderOutline(x, y, width, height, outlineColor)

        val font = Minecraft.getInstance().font
        g.drawString(font, label, x + PAD_X, y + TITLE_Y, 0xFFFFFFFF.toInt(), true)
        g.drawString(font, worldCount, x + width - PAD_X - font.width(worldCount), y + TITLE_Y, 0xFFA0A0A0.toInt(), true)

        // The worlds description wraps and the card grows with it instead of ellipsizing.
        var lineY = y + WORLDS_Y
        for (line in wrappedWorlds) {
            g.drawString(font, line, x + PAD_X, lineY, 0xFFA0A0A0.toInt(), false)
            lineY += font.lineHeight + LINE_SPACING
        }
    }
}

/** A widget in the scrolling list: its offset from the top of the list, its height, and how to build it at a y. */
private typealias ScrollItem = Triple<Int, Int, (Int) -> AbstractButton>

class ProviderScreen(
    private val parent: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    /** Second level: only the Google Drive ways, each explained, under the single "Google Drive" card. */
    private val googleOnly: Boolean = false,
) : WizardScreen(
    Component.translatable(if (googleOnly) "permalan.setup.gchoice.title" else "permalan.setup.provider2.title")
) {

    private var titleY: Int = 12
    private var subtitleY: Int = 24
    private var subtitleLabel: MultiLineLabel = MultiLineLabel.EMPTY
    private var scrollTop: Int = 0
    private var scrollBottom: Int = 0
    private var contentHeight: Int = 0
    private var viewHeight: Int = 0
    private var scrollOffset: Int = 0
    /** Cards of the scrolling list: drawn by [render] clipped to the list, not by the screen. */
    private val scrollWidgets = mutableListOf<AbstractButton>()
    private var maxScroll: Int = 0
    private var baseY: Int = 0
    private var sectionHeaders: List<Pair<Int, Component>> = emptyList()

    override fun init() {
        // Only the player's own clouds: an invite's credential belongs to that one world.
        // "gboxes" accounts belong to one world too: never offered here to reuse for another world.
        val accounts = store.ownAccounts().filterNot { it.provider == "gboxes" }
        val subtitleHeight = layoutTitle()

        val left = width / 2 - COLUMN_WIDTH / 2
        val backY = height - 12 - BUTTON_HEIGHT
        scrollTop = subtitleY + subtitleHeight + 8
        scrollBottom = backY - 8
        viewHeight = scrollBottom - scrollTop

        // Tell identical-looking accounts apart by the worlds that already use them.
        val worldsByAccount = store.knownRemoteWorlds().mapNotNull { (id, _) ->
            store.binding(id)?.let { it.accountId to prettyWorldName(id) }
        }.groupBy({ it.first }, { it.second })

        val headers = mutableListOf<Pair<Int, Component>>()
        val widgetItems = mutableListOf<ScrollItem>()
        var cy = 0

        if (googleOnly) {
            cy = addCard(widgetItems, cy) { y -> googleDriveOneClickCard(left, y) }
            cy = addCard(widgetItems, cy) { y -> gboxesCard(left, y) }
            cy = addCard(widgetItems, cy) { y -> googleDriveCard(left, y) }
            layoutScroll(cy, headers, widgetItems)
            placeScrollItems(widgetItems)
            addBackButton(backY)
            return
        }

        if (accounts.isNotEmpty()) {
            cy = addConnectedSection(accounts, worldsByAccount, left, headers, widgetItems, cy)
        }

        cy = addCard(widgetItems, cy) { y -> googleGroupCard(left, y) }
        cy = addCard(widgetItems, cy) { y -> dropboxCard(left, y) }
        cy = addCard(widgetItems, cy) { y -> s3Card(left, y) }
        cy = addCard(widgetItems, cy) { y -> oneDriveCard(left, y) }

        layoutScroll(cy, headers, widgetItems)
        placeScrollItems(widgetItems)
        addBackButton(backY)
    }

    /** Builds the subtitle and places the title lines; returns the subtitle height. */
    private fun layoutTitle(): Int {
        subtitleLabel = MultiLineLabel.create(
            font,
            colored(
                Component.translatable(if (googleOnly) "permalan.setup.gchoice.subtitle" else "permalan.setup.provider2.subtitle"),
                0xFFA0A0A0.toInt(),
            ),
            COLUMN_WIDTH,
        )
        val subtitleHeight = subtitleLabel.lineCount * (font.lineHeight + 1)
        titleY = 12
        subtitleY = titleY + 12
        return subtitleHeight
    }

    /** Adds a provider card whose height depends on its texts at this width; returns the next offset. */
    private fun addCard(widgetItems: MutableList<ScrollItem>, top: Int, build: (Int) -> ProviderCard): Int {
        val cardHeight = build(0).getHeight()
        widgetItems += Triple(top, cardHeight) { y -> build(y) }
        return top + cardHeight + 4
    }

    /** "Connected" header, one reuse card per saved account, then the "new" header. Returns the next offset. */
    private fun addConnectedSection(
        accounts: List<CloudAccount>,
        worldsByAccount: Map<String, List<String>>,
        left: Int,
        headers: MutableList<Pair<Int, Component>>,
        widgetItems: MutableList<ScrollItem>,
        top: Int,
    ): Int {
        var cy = top
        headers += cy to Component.translatable("permalan.setup.provider2.connected")
        cy += HEADER_TEXT_HEIGHT + 4
        val seen = mutableMapOf<Pair<String, String>, Int>()
        for (account in accounts) {
            val names = worldsByAccount[account.id].orEmpty().distinct()
            val line2Text = if (names.isEmpty()) {
                Component.translatable("permalan.setup.provider2.unused").string
            } else {
                names.joinToString(", ")
            }
            val key = account.label to line2Text
            val occurrence = (seen[key] ?: 0) + 1
            seen[key] = occurrence
            val labelText = if (occurrence > 1) "${account.label} #$occurrence" else account.label
            val count = when (names.size) {
                0 -> Component.translatable("permalan.setup.provider2.no_worlds")
                1 -> Component.translatable("permalan.setup.provider2.world_one")
                else -> Component.translatable("permalan.setup.provider2.worlds", names.size.toString())
            }
            val line2 = Component.literal(line2Text)
            val cardHeight = ConnectedCloudCard.layoutHeight(COLUMN_WIDTH, line2)
            val offset = cy
            widgetItems += Triple(offset, cardHeight) { y ->
                connectedCard(left, y, labelText, count, line2, account)
            }
            cy += cardHeight + 4
        }
        cy += 2
        headers += cy to Component.translatable("permalan.setup.provider2.new")
        cy += HEADER_TEXT_HEIGHT + 4
        return cy
    }

    private fun connectedCard(
        left: Int,
        y: Int,
        labelText: String,
        count: Component,
        line2: Component,
        account: CloudAccount,
    ): AbstractButton =
        ConnectedCloudCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.literal(labelText),
            count,
            line2,
        ) {
            store.bind(levelId, account.id)
            finish(levelId)
        }.also {
            it.setTooltip(Tooltip.create(Component.translatable("permalan.setup.provider2.reuse_tooltip")))
        }

    /** One card for every Google Drive way; it opens the second level that explains each. */
    private fun googleGroupCard(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.translatable("permalan.setup.gchoice.card.name"),
            Difficulty.EASY,
            Component.translatable("permalan.setup.gchoice.card.time"),
            Component.translatable("permalan.setup.gchoice.card.pros"),
            Component.translatable("permalan.setup.gchoice.card.cons"),
        ) {
            Minecraft.getInstance().show(ProviderScreen(this, levelId, store, googleOnly = true))
        }

    private fun googleDriveOneClickCard(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.translatable("permalan.setup.gdrive1.provider_name"),
            Difficulty.EASY,
            Component.translatable("permalan.setup.provider.gdrive1.time"),
            Component.translatable("permalan.setup.provider.gdrive1.pros"),
            Component.translatable("permalan.setup.provider.gdrive1.cons"),
        ) {
            Minecraft.getInstance().show(GoogleDriveOneClickScreen(this, levelId, store))
        }

    /** Google Drive where each friend uses their own account and the creator shares by e-mail. */
    private fun gboxesCard(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.translatable("permalan.gboxes.card.name"),
            Difficulty.EASY,
            Component.translatable("permalan.gboxes.card.time"),
            Component.translatable("permalan.gboxes.card.pros"),
            Component.translatable("permalan.gboxes.card.cons"),
        ) {
            Minecraft.getInstance().show(GboxesSetupScreen(this, levelId, store))
        }

    private fun googleDriveCard(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.translatable("permalan.setup.gscript.provider_name"),
            Difficulty.MEDIUM,
            Component.translatable("permalan.setup.provider.gdrive.time"),
            Component.translatable("permalan.setup.provider.gdrive.pros"),
            Component.translatable("permalan.setup.provider.gdrive.cons"),
        ) {
            Minecraft.getInstance().show(GoogleSetupScreen(this, levelId, store))
        }

    private fun dropboxCard(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.literal("Dropbox"),
            Difficulty.MEDIUM,
            Component.translatable("permalan.setup.provider.dropbox.time"),
            Component.translatable("permalan.setup.provider.dropbox.pros"),
            Component.translatable("permalan.setup.provider.dropbox.cons"),
        ) {
            Minecraft.getInstance().show(DropboxSetupScreen(this, levelId, store))
        }

    private fun s3Card(left: Int, y: Int): ProviderCard =
        ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.translatable("permalan.setup.s3.provider_name"),
            Difficulty.MEDIUM,
            Component.translatable("permalan.setup.s3.provider_time"),
            Component.translatable("permalan.setup.s3.provider_desc"),
            Component.translatable("permalan.setup.s3.provider_cons"),
        ) {
            Minecraft.getInstance().show(S3SetupScreen(this, levelId, store))
        }

    /** Not available yet: shown disabled with a "coming soon" tooltip. */
    private fun oneDriveCard(left: Int, y: Int): ProviderCard {
        val oneDrive = ProviderCard(
            left,
            y,
            COLUMN_WIDTH,
            Component.literal("OneDrive"),
            Difficulty.HARD,
            Component.translatable("permalan.setup.provider.onedrive.time"),
            Component.translatable("permalan.setup.provider.onedrive.pros"),
            Component.translatable("permalan.setup.provider.onedrive.cons"),
        ) {}
        oneDrive.active = false
        oneDrive.setTooltip(Tooltip.create(Component.translatable("permalan.setup.provider.soon")))
        return oneDrive
    }

    private fun layoutScroll(cy: Int, headers: List<Pair<Int, Component>>, widgetItems: List<ScrollItem>) {
        contentHeight = cy
        maxScroll = maxOf(0, contentHeight - viewHeight)
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)
        baseY = scrollTop + if (maxScroll == 0) maxOf(0, (viewHeight - contentHeight) / 2) else -scrollOffset
        sectionHeaders = headers
    }

    /**
     * Adds the scrolling widgets for input only; [render] draws them clipped to the list band, so a card
     * half out of view shows its visible half instead of disappearing.
     */
    private fun placeScrollItems(widgetItems: List<ScrollItem>) {
        scrollWidgets.clear()
        val band = scrollTop until scrollBottom
        for ((offset, itemHeight, build) in widgetItems) {
            val y = baseY + offset
            val widget = build(y)
            addWidget(widget)
            scrollWidgets += widget
            widget.setShown(y + itemHeight > scrollTop && y < scrollBottom) // visible is protected in 26.4
            when (widget) {
                is ProviderCard -> widget.clickBand = band
                is ConnectedCloudCard -> widget.clickBand = band
            }
        }
    }

    private fun addBackButton(backY: Int) {
        addRenderableWidget(
            Button.builder(Component.translatable("gui.back")) {
                onClose()
            }.bounds(width / 2 - HALF_WIDTH / 2, backY, HALF_WIDTH, BUTTON_HEIGHT).build()
        )
    }

    //? if >=1.20.2 {
    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (maxScroll <= 0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    //?} else {
    /*override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (maxScroll <= 0) return super.mouseScrolled(mouseX, mouseY, scrollY)
    *///?}
        if (scrollY == 0.0) return false
        val next = (scrollOffset - (scrollY * SCROLL_STEP).toInt()).coerceIn(0, maxScroll)
        if (next == scrollOffset) return true
        scrollOffset = next
        rebuildWidgets()
        return true
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val left = centerX - COLUMN_WIDTH / 2
        guiGraphics.drawCenteredString(font, title, centerX, titleY, 0xFFFFFFFF.toInt())
        subtitleLabel.drawCentered(guiGraphics, centerX, subtitleY, font.lineHeight + 1)

        guiGraphics.enableScissor(left, scrollTop, left + COLUMN_WIDTH, scrollBottom)
        for ((offset, text) in sectionHeaders) {
            val y = baseY + offset
            if (y + font.lineHeight > scrollTop && y < scrollBottom) {
                guiGraphics.drawString(font, text, left + 2, y, 0xFFD966.toInt(), true)
            }
        }
        val listMouseY = if (mouseY in scrollTop until scrollBottom) mouseY else -1
        //? if >=26.4 {
        /*for (w in scrollWidgets) w.extractRenderState(guiGraphics)
        *///?} else
        for (w in scrollWidgets) w.render(guiGraphics, mouseX, listMouseY, partialTick)
        guiGraphics.disableScissor()
        if (maxScroll > 0) drawScrollbar(guiGraphics, left)
    }

    /** Visible scrollbar beside the column, with ▲/▼ hints while more content is out of view. */
    private fun drawScrollbar(guiGraphics: GuiGraphics, left: Int) {
        val trackX = minOf(left + COLUMN_WIDTH + 4, width - 6)
        val trackHeight = scrollBottom - scrollTop
        if (trackHeight <= 0) return
        guiGraphics.fill(trackX, scrollTop, trackX + 4, scrollBottom, 0x60000000)
        val thumbHeight = maxOf(12, trackHeight * viewHeight / contentHeight).coerceAtMost(trackHeight)
        val thumbY = scrollTop + (trackHeight - thumbHeight) * scrollOffset / maxScroll
        guiGraphics.fill(trackX, thumbY, trackX + 4, thumbY + thumbHeight, 0xFFC0C0C0.toInt())
        val arrowX = minOf(trackX - 1, width - 8)
        if (scrollOffset < maxScroll) {
            guiGraphics.drawString(font, "▼", arrowX, scrollBottom - font.lineHeight, HoplineUi.CAPTION, true)
        }
        if (scrollOffset > 0) {
            guiGraphics.drawString(font, "▲", arrowX, scrollTop, HoplineUi.CAPTION, true)
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private companion object {
        const val HEADER_TEXT_HEIGHT = 11
        const val SCROLL_STEP = 24.0
    }
}

class DropboxSetupScreen(
    parent: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    private val onConnected: ((dev.permalan.config.CloudAccount) -> Unit)? = null,
) : StepWizardScreen(Component.translatable("permalan.setup.dropbox.title"), parent) {

    private var appKeyText: String = store.ownAccounts()
        .filter { it.provider == "dropbox" }
        .maxByOrNull { it.createdAt }
        ?.appKey
        ?: ""
    private var connected: Boolean = false
    private val signInLink = SignInLink()
    private var connector: DropboxConnector? = null
    private var connectButton: Button? = null

    private fun page(
        n: Int,
        actions: List<Pair<String, () -> Unit>> = emptyList(),
        images: List<WizardImage> = emptyList(),
        note: Component? = null,
    ): WizardStep = WizardStep(
        titleKey = "permalan.setup.dbx.p$n.title",
        bodyKey = "permalan.setup.dbx.p$n.body",
        actions = actions,
        note = note,
        images = images,
    )

    /** Screenshots of the Dropbox console in Spanish, or in English for any other game language. */
    private val spanishShots: Boolean =
        Minecraft.getInstance().options.languageCode.lowercase(Locale.ROOT).startsWith("es")

    private fun dropboxImage(name: String, width: Int, height: Int, enHeight: Int = height): WizardImage = WizardImage(
        texture = dev.hopline.compat.resourceId(
            "permalan",
            if (spanishShots) "textures/gui/dropbox/$name.png" else "textures/gui/dropbox/en/$name.png",
        ),
        width = width,
        height = if (spanishShots) height else enHeight,
        captionKey = "permalan.wizardimg.dbx_$name",
    )

    override val steps: List<WizardStep> = listOf(
        page(
            1,
            actions = listOf(
                "permalan.setup.dropbox.open_console" to {
                    openLink(DROPBOX_CREATE_APP_URL)
                }
            ),
            note = Component.translatable("permalan.setup.dropbox.note"),
        ),
        page(2, images = listOf(dropboxImage("01_crear", 640, 408))),
        page(3, images = listOf(dropboxImage("02_permisos", 640, 317))),
        page(
            4,
            actions = listOf(
                "permalan.setup.dropbox.copy_uri" to {
                    Minecraft.getInstance().keyboardHandler.clipboard = DROPBOX_REDIRECT_URI
                    status = Component.translatable("permalan.setup.dropbox.copied")
                    statusColor = 0xFFFFFFFF.toInt()
                }
            ),
            images = listOf(dropboxImage("03_redireccion", 640, 230)),
        ),
        page(5, images = listOf(dropboxImage("04_clave", 640, 235))),
        page(6, images = listOf(dropboxImage("05_aviso", 640, 560, enHeight = 520))),
        page(7, images = listOf(dropboxImage("06_permitir", 640, 490))),
        page(8),
    )

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        val keyBox = EditBox(
            font,
            left,
            top,
            width,
            BUTTON_HEIGHT,
            Component.translatable("permalan.setup.dropbox.app_key"),
        )
        keyBox.setMaxLength(32)
        keyBox.setHint(Component.translatable("permalan.setup.dropbox.app_key"))
        keyBox.value = appKeyText
        keyBox.setEditable(!busy && !connected)
        keyBox.setResponder { text ->
            appKeyText = text
            connectButton?.active = !busy && !connected && text.isNotBlank()
        }
        addRenderableWidget(keyBox)

        val btnY = top + BUTTON_HEIGHT + 6
        var y = btnY
        if (connected) {
            connectButton = null
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.done")) {
                    finish(levelId)
                }.bounds(left, y, width, BUTTON_HEIGHT).build()
            )
            y += BUTTON_HEIGHT
        } else {
            val connectBtn = Button.builder(Component.translatable("permalan.setup.dropbox.connect")) {
                startConnect()
            }.bounds(left, y, width, BUTTON_HEIGHT).build()
            connectBtn.active = !busy && appKeyText.isNotBlank()
            connectButton = connectBtn
            addRenderableWidget(connectBtn)
            y += BUTTON_HEIGHT
            if (busy && signInLink.url != null) {
                y += 6
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.setup.copy_link")) { pressed ->
                        signInLink.copy()
                        pressed.message = Component.translatable("permalan.setup.link_copied")
                    }.bounds(left, y, width, BUTTON_HEIGHT).build(),
                )
                y += BUTTON_HEIGHT
            }
        }

        return y
    }

    private fun startConnect() {
        val key = appKeyText.trim()
        signInLink.clear()
        busy = true
        status = Component.translatable("permalan.setup.dropbox.waiting")
        statusColor = 0xFFFFFFFF.toInt()

        lateinit var conn: DropboxConnector
        conn = DropboxConnector(openBrowser = { url ->
            signInLink.open(url)
            Minecraft.getInstance().execute {
                if (connector === conn) rebuildWidgets()
            }
        })
        connector = conn
        rebuildWidgets()

        conn.connect(key).thenAccept { result ->
            Minecraft.getInstance().execute {
                if (connector !== conn) return@execute
                signInLink.clear()
                busy = false
                when (result) {
                    is ConnectResult.Ok -> {
                        val acc = store.addAccount("dropbox", key, result.refreshToken, "Dropbox")
                        if (onConnected != null) onConnected.invoke(acc) else store.bind(levelId, acc.id)
                        connected = true
                        val freeGib = String.format(Locale.ROOT, "%.1f", result.quota.freeBytes / GIB_BYTES)
                        status = Component.translatable("permalan.setup.dropbox.connected", freeGib)
                        statusColor = 0xFF55FF55.toInt()
                    }
                    is ConnectResult.Failed -> {
                        status = Component.translatable(result.reasonKey, result.detail ?: "")
                        statusColor = 0xFFFF5555.toInt()
                    }
                }
                rebuildWidgets()
            }
        }
    }

    override fun onCancelBusy() {
        signInLink.clear()
        connector?.cancel()
    }

    override fun removed() {
        if (busy) {
            signInLink.clear()
            connector?.cancel()
        }
        super.removed()
    }
}

/** "PermaLAN-New_World-fe2a9cf7" -> "New World". */
internal fun prettyWorldName(levelId: String): String =
    levelId.removePrefix("PermaLAN-").replace(Regex("-[0-9a-f]{8}(\\.permalan-old)?$"), "").replace('_', ' ')

