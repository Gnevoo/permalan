// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.CachedLabel
import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.colored
import dev.hopline.compat.currentScreen
import dev.hopline.compat.drawCentered
import dev.hopline.compat.scrollY
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.access.LocalAccess
import dev.permalan.access.Permission
import dev.permalan.access.PermissionEditor
import dev.permalan.access.WorldAuthority
import dev.permalan.access.WorldPermissions
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/** What each player may do in the world. Only its creator can change it; the others see how it is. */
class PlayerPermissionsScreen(
    private val parent: Screen?,
    private val world: LocalAccess.World,
) : HoplineScreen(Component.translatable("permalan.perms.title")) {

    private var permissions: WorldPermissions? = null
    private var players: List<PermissionEditor.Player> = emptyList()
    private val changes = LinkedHashMap<PermissionEditor.Player, Set<Permission>>()
    private var mayClaim = false
    private var loadStarted = false
    private var busy = true
    private var status: Component? = null
    private var statusColor = HoplineScreen.TEXT
    private var listTop = LIST_TOP
    private var listBottom = 0
    private var list: PlayerList? = null
    private val statusLabel = CachedLabel()

    private val editable: Boolean get() = !busy && permissions?.isCreator(WorldAuthority.local.ownKey) == true

    override fun init() {
        if (!loadStarted) {
            loadStarted = true
            load()
        }
        val column = columnWidth()
        val left = (width - column) / 2
        val buttonY = height - 26
        listBottom = (height - FOOTER_HEIGHT).coerceAtLeast(listTop + ITEM_HEIGHT)
        val rows = PlayerList(listBottom - listTop)
        list = rows
        addRenderableWidget(rows)
        refreshRows(keepScroll = false)

        val action = when {
            editable -> Button.builder(Component.translatable("permalan.settings.save")) { save() }
            mayClaim && !busy -> Button.builder(Component.translatable("permalan.perms.claim")) { confirmClaim() }
            else -> null
        }
        if (action == null) {
            addRenderableWidget(
                Button.builder(Component.translatable("gui.back")) { onClose() }
                    .bounds(width / 2 - 75, buttonY, 150, BUTTON_HEIGHT).build(),
            )
            return
        }
        val half = (column - GAP) / 2
        addRenderableWidget(action.bounds(left, buttonY, half, BUTTON_HEIGHT).build())
        addRenderableWidget(
            Button.builder(Component.translatable("gui.cancel")) { onClose() }
                .bounds(left + half + GAP, buttonY, half, BUTTON_HEIGHT).build(),
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, 8, HoplineScreen.TEXT)
        guiGraphics.drawCenteredString(font, creatorLine(), centerX, 20, HoplineScreen.MUTED)
        if (!busy && players.isEmpty()) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.perms.no_players"),
                centerX,
                (listTop + listBottom - font.lineHeight) / 2,
                HoplineScreen.MUTED,
            )
        }
        val text = status ?: hint() ?: return
        val color = if (status == null) HoplineScreen.MUTED else statusColor
        statusLabel.get(text, color, columnWidth()) {
            dev.hopline.compat.multiLineLabel(font, columnWidth(), 2, colored(text, color))
        }.drawCentered(guiGraphics, centerX, listBottom + 4, font.lineHeight + 1)
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun columnWidth() = COLUMN_WIDTH.coerceAtMost(width - 30)

    private fun creatorLine(): Component = when {
        permissions != null -> Component.translatable("permalan.perms.creator", permissions!!.creator.name)
        busy -> Component.translatable("permalan.settings.loading")
        else -> Component.translatable("permalan.perms.no_creator")
    }

    private fun hint(): Component? = when {
        busy -> null
        editable -> Component.translatable("permalan.perms.hint")
        permissions != null -> Component.translatable("permalan.perms.only_creator")
        else -> null
    }

    private fun load() = inBackground {
        val known = WorldAuthority.local.refresh(world.backend, world.cloudId)
        show(known, null)
    }

    private fun save() {
        val wanted = LinkedHashMap(changes)
        if (wanted.isEmpty()) return onClose()
        start(Component.translatable("permalan.settings.saving"))
        inBackground {
            PermissionEditor.save(world, wanted)
            onScreen { onClose() }
        }
    }

    private fun confirmClaim() {
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    mc.show(this)
                    if (confirmed) claim()
                },
                Component.translatable("permalan.perms.claim"),
                Component.translatable("permalan.perms.claim.confirm"),
                Component.translatable("gui.yes"),
                Component.translatable("gui.no"),
            ),
        )
    }

    private fun claim() {
        start(Component.translatable("permalan.settings.saving"))
        inBackground {
            val claimed = PermissionEditor.claim(world)
            show(
                claimed ?: WorldAuthority.local.current(world.cloudId),
                if (claimed == null) Component.translatable("permalan.perms.failed", "") else null,
            )
        }
    }

    /** Worker thread: finds the players and shows everything. */
    private fun show(known: WorldPermissions?, problem: Component?) {
        val found = PermissionEditor.players(world, known)
        val claimable = PermissionEditor.mayClaim()
        onScreen {
            permissions = known
            players = found
            mayClaim = claimable
            finish(problem)
        }
    }

    private fun start(text: Component) {
        busy = true
        status = text
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()
    }

    private fun finish(problem: Component?) {
        busy = false
        status = problem
        statusColor = HoplineScreen.ERROR
        rebuildWidgets()
    }

    private fun inBackground(work: () -> Unit) {
        Thread({
            try {
                work()
            } catch (e: Exception) {
                PermaLan.LOG.warn("The world's permissions could not be read or changed", e)
                onScreen { finish(Component.translatable("permalan.perms.failed", e.message ?: e.javaClass.simpleName)) }
            }
        }, "PermaLAN-Perms").apply { isDaemon = true }.start()
    }

    private fun onScreen(action: () -> Unit) {
        val mc = Minecraft.getInstance()
        mc.execute { if (mc.currentScreen === this) action() }
    }

    private fun granted(player: PermissionEditor.Player): Set<Permission> =
        changes[player] ?: permissions?.member(player.uuid)?.permissions.orEmpty()

    private fun toggle(player: PermissionEditor.Player, permission: Permission) {
        val before = granted(player)
        changes[player] = if (permission in before) before - permission else before + permission
        refreshRows(keepScroll = true)
    }

    private fun refreshRows(keepScroll: Boolean) {
        val rows = list ?: return
        val scroll = if (keepScroll) rows.scrollY else 0.0
        rows.replaceEntries(players.map { PlayerRow(it) })
        rows.scrollY = scroll
    }

    private inner class PlayerList(height: Int) :
        RowList<PlayerRow>(Minecraft.getInstance(), this@PlayerPermissionsScreen.width, height, listTop, ITEM_HEIGHT) {
        override fun getRowWidth(): Int = columnWidth()
    }

    private inner class PlayerRow(private val player: PermissionEditor.Player) : ContainerObjectSelectionList.Entry<PlayerRow>() {
        private val buttons: List<Button> = granted(player).let { granted ->
            Permission.values().map { permission ->
                val on = permission in granted
                val label = Component.literal((if (on) "☑ " else "☐ ") + Component.translatable("permalan.perms.${permission.id}").string)
                Button.builder(colored(label, if (on) HoplineScreen.GOOD else HoplineScreen.MUTED)) { toggle(player, permission) }
                    .bounds(0, 0, font.width(label) + 8, ITEM_BUTTON_HEIGHT).build().also {
                        it.setTooltip(Tooltip.create(Component.translatable("permalan.perms.${permission.id}.tooltip")))
                        it.active = editable
                    }
            }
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
            var x = left + width - 2
            for (button in buttons.asReversed()) {
                x -= button.width
                button.x = x
                button.y = top + (height - ITEM_BUTTON_HEIGHT) / 2
                button.render(guiGraphics, mouseX, mouseY, partialTick)
                x -= 2
            }
            val name = font.ellipsize(player.name, (x - left - 8).coerceAtLeast(16))
            guiGraphics.drawString(font, name, left + 4, top + (height - font.lineHeight) / 2, HoplineScreen.TEXT, false)
        }

        override fun children(): List<GuiEventListener> = buttons

        override fun narratables(): List<NarratableEntry> = buttons
    }

    private companion object {
        private const val COLUMN_WIDTH = 340
        private const val LIST_TOP = 34
        private const val FOOTER_HEIGHT = 54
        private const val GAP = 8
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val ITEM_BUTTON_HEIGHT = 18
        private const val ITEM_HEIGHT = 22
    }
}
