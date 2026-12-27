// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.RowList
import dev.hopline.client.ui.ellipsize
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.cloud.gboxes.BoxIndex
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gboxes.DriveFiles
import dev.permalan.cloud.gdrive.DriveAuthException
import dev.permalan.cloud.gdrive.DriveFailure
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.config.CloudAccount
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.ContainerObjectSelectionList
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

/**
 * Share management for a `gboxes` world (the creator's account): lists the e-mails that have access
 * to the world's Drive folder, lets the creator add a friend by e-mail (that friend then joins with
 * their own Google account) and remove a friend's access at any time.
 */
class GboxesShareScreen(
    private val parent: Screen?,
    private val account: CloudAccount,
) : HoplineScreen(Component.translatable("permalan.gboxes.share.title")) {

    private var files: DriveFiles? = null
    private var index: BoxIndex? = null

    /** (permissionId, email) of everyone with access; null until the first load succeeds. */
    private var access: List<Pair<String, String>>? = null
    private var loadError: Component? = null
    private var busy: Boolean = false
    private var status: Component? = null
    private var statusColor: Int = HoplineScreen.MUTED
    private var emailText: String = ""
    private var attemptId: Int = 0

    private var listTop: Int = LIST_TOP
    private var listBottom: Int = 160
    private var inputY: Int = 0
    private var statusY: Int = 0

    private val listRowWidth: Int get() = minOf(MAX_ROW_WIDTH, width - 20)
    private fun hintLines(): List<FormattedCharSequence> =
        font.split(Component.translatable("permalan.gboxes.share.hint"), width - 20)

    override fun init() {
        val centerX = width / 2
        val left = centerX - listRowWidth / 2
        val hint = hintLines()

        listTop = maxOf(LIST_TOP, HINT_Y + hint.size * (font.lineHeight + 1) + 4)
        val doneY = height - 24
        inputY = doneY - 8 - BUTTON_HEIGHT
        statusY = (inputY - 6 - 2 * (font.lineHeight + 1)).coerceAtLeast(listTop)
        listBottom = (statusY - 2).coerceAtLeast(listTop + MIN_LIST_HEIGHT)

        val list = ShareList(Minecraft.getInstance(), width, listBottom - listTop, listTop, ROW_HEIGHT)
        addRenderableWidget(list)
        list.replaceEntries((access ?: emptyList()).map { AccessEntry(it) })

        if (access != null) {
            val boxWidth = listRowWidth - SHARE_BTN_WIDTH - INPUT_GAP
            val box = EditBox(
                font,
                left,
                inputY,
                boxWidth,
                BUTTON_HEIGHT,
                Component.translatable("permalan.gboxes.share.email_hint"),
            )
            box.setMaxLength(254)
            box.setHint(Component.translatable("permalan.gboxes.share.email_hint"))
            box.value = emailText
            box.setEditable(!busy)
            box.setResponder { text -> emailText = text }
            addRenderableWidget(box)

            val shareBtn = Button.builder(Component.translatable("permalan.gboxes.share.add")) {
                shareClicked()
            }.bounds(left + boxWidth + INPUT_GAP, inputY, SHARE_BTN_WIDTH, BUTTON_HEIGHT).build()
            shareBtn.active = !busy
            addRenderableWidget(shareBtn)
        } else if (loadError != null) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.gboxes.share.retry")) {
                    startLoad()
                    rebuildWidgets()
                }.bounds(left, inputY, listRowWidth, BUTTON_HEIGHT).build(),
            )
        }

        addRenderableWidget(
            Button.builder(Component.translatable("gui.done")) {
                onClose()
            }.bounds(centerX - BUTTON_WIDTH / 2, doneY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
        )

        if (access == null && loadError == null && !busy) startLoad()
    }

    private fun startLoad() {
        val myAttempt = ++attemptId
        busy = true
        loadError = null
        status = null
        statusColor = HoplineScreen.MUTED
        Thread({
            try {
                val files = DriveFiles(DriveTokenSource(account.refreshToken))
                val index = BoxWorld.loadIndex(files, account.appKey)
                val perms = files.listPermissions(index.folder)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    this.files = files
                    this.index = index
                    access = perms
                    loadError = null
                    busy = false
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn("Gboxes share: loading permissions failed: {}", e.javaClass.simpleName)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    busy = false
                    loadError = shareError(e)
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-GboxesShareLoad").apply { isDaemon = true }.start()
    }

    private fun shareClicked() {
        val files = files ?: return
        val index = index ?: return
        val email = emailText.trim()
        if (!email.contains("@") || !email.contains(".")) {
            status = Component.translatable("permalan.gboxes.share.invalid_email")
            statusColor = HoplineScreen.ERROR
            return
        }
        val myAttempt = ++attemptId
        busy = true
        status = Component.translatable("permalan.gboxes.share.sharing", email)
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()
        Thread({
            try {
                files.share(index.folder, email)
                val perms = files.listPermissions(index.folder)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    access = perms
                    emailText = ""
                    busy = false
                    status = Component.translatable("permalan.gboxes.share.shared", email)
                    statusColor = HoplineUi.SUCCESS
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                fail(myAttempt, e)
            }
        }, "PermaLAN-GboxesShare").apply { isDaemon = true }.start()
    }

    private fun removeClicked(permissionId: String, email: String) {
        val files = files ?: return
        val index = index ?: return
        val myAttempt = ++attemptId
        busy = true
        status = Component.translatable("permalan.gboxes.share.removing", email)
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()
        Thread({
            try {
                files.removePermission(index.folder, permissionId)
                val perms = files.listPermissions(index.folder)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    access = perms
                    busy = false
                    status = Component.translatable("permalan.gboxes.share.removed", email)
                    statusColor = HoplineUi.SUCCESS
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                fail(myAttempt, e)
            }
        }, "PermaLAN-GboxesShare").apply { isDaemon = true }.start()
    }

    private fun fail(myAttempt: Int, e: Exception) {
        PermaLan.LOG.warn("Gboxes share: operation failed: {}", e.javaClass.simpleName)
        Minecraft.getInstance().execute {
            if (attemptId != myAttempt) return@execute
            busy = false
            status = shareError(e)
            statusColor = HoplineScreen.ERROR
            rebuildWidgets()
        }
    }

    /** Maps a Google Drive failure to a message the player can act on. */
    private fun shareError(e: Exception): Component {
        val failure = DriveProblems.failureOf(e)
        val code = (e as? DriveAuthException)?.code ?: e.javaClass.simpleName
        return when (failure) {
            DriveFailure.SIGN_IN_AGAIN ->
                Component.translatable("permalan.gboxes.share.err_signin_again")
            DriveFailure.BROKER_DOWN ->
                Component.translatable("permalan.gboxes.share.err_broker_down")
            DriveFailure.RATE_LIMITED ->
                Component.translatable("permalan.gboxes.share.err_rate_limited")
            else -> Component.translatable("permalan.gboxes.share.err_other", code)
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        guiGraphics.drawCenteredString(font, title, centerX, TITLE_Y, HoplineScreen.TEXT)
        hintLines().forEachIndexed { i, line ->
            guiGraphics.drawCenteredString(font, line, centerX, HINT_Y + i * (font.lineHeight + 1), COLOR_MUTED)
        }
        val rows = access
        val error = loadError
        when {
            error != null -> drawCenteredBlock(guiGraphics, font.split(error, width - 30), centerX, HoplineScreen.ERROR)
            rows == null -> {
                val y = (listTop + listBottom - font.lineHeight) / 2
                guiGraphics.drawCenteredString(
                    font,
                    Component.translatable("permalan.gboxes.share.loading"),
                    centerX,
                    y,
                    COLOR_MUTED,
                )
            }
            rows.isEmpty() -> drawCenteredBlock(
                guiGraphics,
                font.split(Component.translatable("permalan.gboxes.share.empty"), listRowWidth),
                centerX,
                COLOR_MUTED,
            )
        }
        status?.let { st ->
            font.split(st, width - 30).take(2).forEachIndexed { i, line ->
                guiGraphics.drawCenteredString(font, line, centerX, statusY + i * (font.lineHeight + 1), statusColor)
            }
        }
    }

    /** Draws [lines] vertically centred in the list area. */
    private fun drawCenteredBlock(
        guiGraphics: GuiGraphics,
        lines: List<FormattedCharSequence>,
        centerX: Int,
        color: Int,
    ) {
        val lineHeight = font.lineHeight + 1
        val y = (listTop + listBottom - lines.size * lineHeight) / 2
        lines.forEachIndexed { i, line ->
            guiGraphics.drawCenteredString(font, line, centerX, y + i * lineHeight, color)
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    override fun removed() {
        attemptId++
        super.removed()
    }

    // ---- List and rows ----

    private inner class ShareList(
        mc: Minecraft,
        width: Int,
        height: Int,
        y: Int,
        itemHeight: Int,
    ) : RowList<AccessEntry>(mc, width, height, y, itemHeight) {
        override fun getRowWidth(): Int = listRowWidth
    }

    private inner class AccessEntry(
        private val row: Pair<String, String>,
    ) : ContainerObjectSelectionList.Entry<AccessEntry>() {

        private val removeBtn: Button = Button.builder(Component.translatable("permalan.gboxes.share.remove")) {
            removeClicked(row.first, row.second)
        }.bounds(0, 0, REMOVE_BTN_WIDTH, ITEM_BTN_HEIGHT).build()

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
            val maxTextWidth = width - REMOVE_BTN_WIDTH - 12
            guiGraphics.drawString(
                font,
                font.ellipsize(row.second, maxTextWidth),
                left + 4,
                top + (height - font.lineHeight) / 2,
                HoplineScreen.TEXT,
                false,
            )
            removeBtn.x = left + width - REMOVE_BTN_WIDTH - 2
            removeBtn.y = top + (height - ITEM_BTN_HEIGHT) / 2
            removeBtn.active = !busy
            removeBtn.render(guiGraphics, mouseX, mouseY, partialTick)
        }

        override fun children(): List<GuiEventListener> = listOf(removeBtn)

        override fun narratables(): List<NarratableEntry> = listOf(removeBtn)
    }

    private companion object {
        private const val MAX_ROW_WIDTH = 368
        private const val BUTTON_WIDTH = 200
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val REMOVE_BTN_WIDTH = 60
        private const val SHARE_BTN_WIDTH = 80
        private const val ITEM_BTN_HEIGHT = 18
        private const val ROW_HEIGHT = 24
        private const val TITLE_Y = 8
        private const val HINT_Y = 20
        private const val LIST_TOP = 36
        private const val MIN_LIST_HEIGHT = 40
        private const val INPUT_GAP = 6
        private const val COLOR_MUTED = HoplineScreen.MUTED
    }
}
