// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineConfirmScreen
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.client.PermaLanClient
import dev.permalan.client.setup.GoogleDriveOneClickScreen
import dev.permalan.cloud.gdrive.revokeGoogleToken
import dev.permalan.config.CloudAccount
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Cloud accounts of this PC, opened from PermaLAN's page in Hopline's settings: which account each
 * world's cloud belongs to, a way to remove one no world uses, and a button to connect another
 * Google account. Works without being in a world.
 */
class AccountsScreen(private val parent: Screen?) :
    HoplineScreen(Component.translatable("permalan.accounts.title")) {

    private val store get() = PermaLanClient.store

    private var rows: List<AccountRow> = emptyList()
    private var listTop: Int = LIST_TOP
    private var listBottom: Int = 160

    private val listRowWidth: Int get() = minOf(MAX_ROW_WIDTH, width - 24)
    private fun hintLines() = font.split(Component.translatable("permalan.accounts.hint"), width - 20)

    override fun init() {
        rows = loadRows()
        val centerX = width / 2

        listTop = maxOf(LIST_TOP, TITLE_Y + 12, HINT_Y + hintLines().size * (font.lineHeight + 1) + 4)
        listBottom = (height - 56).coerceAtLeast(listTop + MIN_LIST_HEIGHT)

        val list = AccountList(Minecraft.getInstance(), width, listBottom - listTop, listTop, ROW_HEIGHT)
        addRenderableWidget(list)
        list.replaceEntries(rows.map { AccountEntry(it) })

        val left = centerX - BUTTON_WIDTH / 2
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.accounts.connect")) {
                Minecraft.getInstance().show(
                    GoogleDriveOneClickScreen(
                        this,
                        "",
                        store,
                        onConnected = { Minecraft.getInstance().show(AccountsScreen(parent)) },
                    ),
                )
            }.bounds(left, height - 48, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
        )
        addRenderableWidget(
            Button.builder(Component.translatable("gui.done")) {
                onClose()
            }.bounds(left, height - 24, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
        )
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)
        hintLines().forEachIndexed { i, line ->
            guiGraphics.drawCenteredString(font, line, centerX, HINT_Y + i * (font.lineHeight + 1), COLOR_MUTED)
        }
        if (rows.isEmpty()) {
            val emptyY = (listTop + listBottom - font.lineHeight) / 2
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.accounts.empty"),
                centerX,
                emptyY,
                COLOR_MUTED,
            )
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private fun loadRows(): List<AccountRow> {
        val all = try {
            store.accounts()
        } catch (t: Exception) {
            PermaLan.LOG.warn("Cloud accounts screen: listing accounts failed: {}", t.javaClass.simpleName)
            emptyList()
        }
        return all.map { account ->
            val worlds = try {
                store.worldsUsing(account.id)
            } catch (t: Exception) {
                PermaLan.LOG.warn("Cloud accounts screen: counting worlds failed: {}", t.javaClass.simpleName)
                0
            }
            AccountRow(
                account = account,
                name = displayName(account, all),
                meta = metaLine(account, worlds),
                worlds = worlds,
                canShare = account.provider == "gboxes" && account.appKey.startsWith("c:"),
            )
        }
    }

    /** The account's label, plus the date it was connected when another account shares the same label. */
    private fun displayName(account: CloudAccount, all: List<CloudAccount>): String {
        if (all.count { it.label == account.label } <= 1) return account.label
        val date = twinDateFormat().format(Instant.ofEpochMilli(account.createdAt))
        return Component.translatable("permalan.clouds.account_added", account.label, date).string
    }

    private fun providerName(provider: String): String = when (provider) {
        "gdrive", "gscript" -> "Google Drive"
        "gboxes" -> "Google Drive"
        "dropbox" -> "Dropbox"
        "s3" -> "S3"
        else -> provider
    }

    /** Second line of a row: provider, where the account came from, and how many worlds use it. */
    private fun metaLine(account: CloudAccount, worlds: Int): String {
        val origin = Component.translatable(
            if (account.fromInvite) "permalan.accounts.from_invite" else "permalan.accounts.own"
        ).string
        val used = when (worlds) {
            0 -> Component.translatable("permalan.accounts.used_none")
            1 -> Component.translatable("permalan.accounts.used_one")
            else -> Component.translatable("permalan.accounts.used", worlds)
        }.string
        return "${providerName(account.provider)}  ·  $origin  ·  $used"
    }

    private fun confirmRemove(row: AccountRow) {
        if (row.worlds > 0) return
        val mc = Minecraft.getInstance()
        mc.show(
            HoplineConfirmScreen(
                { confirmed ->
                    if (confirmed) removeAccount(row.account)
                    mc.show(AccountsScreen(parent))
                },
                Component.translatable("permalan.accounts.remove_confirm.title", row.name),
                Component.translatable("permalan.accounts.remove_confirm.body"),
                Component.translatable("permalan.accounts.remove"),
                Component.translatable("gui.cancel"),
            ),
        )
    }

    private fun removeAccount(account: CloudAccount) {
        val removed = try {
            store.removeAccount(account.id)
        } catch (t: Exception) {
            PermaLan.LOG.warn("Cloud accounts screen: removing the account failed: {}", t.javaClass.simpleName)
            false
        }
        if (!removed) return
        if (account.provider != "gdrive") return
        // An invite account carries the world owner's token: revoking it would lock the owner and every guest out.
        if (account.fromInvite) return
        // Best effort off the render thread: the refresh token is never logged, and failures are ignored.
        Thread({
            try {
                if (!revokeGoogleToken(account.refreshToken)) {
                    PermaLan.LOG.warn("Google Drive token revoke was not confirmed")
                }
            } catch (t: Exception) {
                PermaLan.LOG.warn("Google Drive token revoke failed: {}", t.javaClass.simpleName)
            }
        }, "PermaLAN-DriveRevoke").apply { isDaemon = true }.start()
    }

    // ---- List and rows ----

    private inner class AccountList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<AccountEntry>(mc, width, height, y, itemHeight) {
        override fun getRowWidth(): Int = listRowWidth
    }

    private inner class AccountEntry(
        private val row: AccountRow,
    ) : ContainerObjectSelectionList.Entry<AccountEntry>() {

        private val removeBtn: Button = run {
            val builder = Button.builder(Component.translatable("permalan.accounts.remove")) {
                confirmRemove(row)
            }.bounds(0, 0, REMOVE_BTN_WIDTH, ITEM_BTN_HEIGHT)
            if (row.worlds > 0) {
                builder.tooltip(
                    Tooltip.create(Component.translatable("permalan.accounts.remove_tooltip", row.worlds)),
                )
            }
            builder.build().apply { active = row.worlds == 0 }
        }

        /** Only the creator of a gboxes world manages who has access to its folder. */
        private val shareBtn: Button = Button.builder(Component.translatable("permalan.gboxes.share.action")) {
            Minecraft.getInstance().show(GboxesShareScreen(this@AccountsScreen, row.account))
        }.bounds(0, 0, SHARE_BTN_WIDTH, ITEM_BTN_HEIGHT).build()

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
            val buttonsWidth = REMOVE_BTN_WIDTH + if (row.canShare) SHARE_BTN_WIDTH + 4 else 0
            val maxTextWidth = width - buttonsWidth - 12
            guiGraphics.drawString(font, font.ellipsize(row.name, maxTextWidth), left + 4, top + 4, HoplineScreen.TEXT, false)
            guiGraphics.drawString(font, font.ellipsize(row.meta, maxTextWidth), left + 4, top + 16, COLOR_MUTED, false)
            removeBtn.x = left + width - REMOVE_BTN_WIDTH - 2
            removeBtn.y = top + (height - ITEM_BTN_HEIGHT) / 2
            removeBtn.active = row.worlds == 0
            removeBtn.render(guiGraphics, mouseX, mouseY, partialTick)
            if (row.canShare) {
                shareBtn.x = removeBtn.x - SHARE_BTN_WIDTH - 4
                shareBtn.y = removeBtn.y
                shareBtn.render(guiGraphics, mouseX, mouseY, partialTick)
            }
        }

        override fun children(): List<GuiEventListener> =
            if (row.canShare) listOf(removeBtn, shareBtn) else listOf(removeBtn)

        override fun narratables(): List<NarratableEntry> =
            if (row.canShare) listOf(removeBtn, shareBtn) else listOf(removeBtn)
    }

    private fun twinDateFormat(): DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM HH:mm", gameLocale()).withZone(ZoneId.systemDefault())

    private companion object {
        private const val MAX_ROW_WIDTH = 368
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val REMOVE_BTN_WIDTH = 60
        private const val SHARE_BTN_WIDTH = 64
        private const val ITEM_BTN_HEIGHT = 18
        private const val ROW_HEIGHT = 32
        private const val TITLE_Y = 8
        private const val HINT_Y = 20
        private const val LIST_TOP = 36
        private const val MIN_LIST_HEIGHT = 40
        private const val COLOR_MUTED = HoplineScreen.MUTED
    }
}

/** One account row: the account, the texts shown and how many local worlds use it. */
private data class AccountRow(
    val account: CloudAccount,
    val name: String,
    val meta: String,
    val worlds: Int,
    val canShare: Boolean = false,
)
