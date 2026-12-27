// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.openLocalWorld
import dev.permalan.client.ui.DriveBrokerDownScreen
import dev.hopline.compat.setShown
import dev.hopline.compat.show
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.hopline.compat.textFormatter
import dev.permalan.PermaLan
import dev.permalan.cloud.Backends
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gdrive.DriveFailure
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.compat.InputCodes
import dev.permalan.compat.PlainScreen
import dev.permalan.compat.isServerAddress
import dev.permalan.invite.Invite
import dev.permalan.invite.InviteCodec
import dev.permalan.join.JoinDecision
import dev.permalan.join.JoinPlanner
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseStatus
import dev.hopline.p2p.P2pClient
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.chat.Component
import java.io.IOException
import java.util.Locale

class JoinPermaLanScreen @JvmOverloads constructor(
    private val parent: Screen?,
    /** Set when opened for a local PermaLAN world from the singleplayer list: starts at once, never shown. */
    private val autoInvite: Invite? = null,
    private val localLevelId: String? = null,
) : PlainScreen(Component.translatable("permalan.join.title")) {

    private var addressText: String = ""
    private var autoStarted: Boolean = false
    private var busy: Boolean = false
    // Bumped on the client thread, compared by worker threads to drop stale attempts.
    @Volatile
    private var attemptId: Int = 0
    private var status: Component? = null
    private var statusColor: Int = 0xFFFFFFFF.toInt()
    private var statusY: Int = 0
    private var titleY: Int = 0

    /** Local world to open when the cloud copy is empty and this screen was not opened for a local world. */
    private var pendingLocalLevelId: String? = null
    private var knownWorldsShown: Boolean = false
    private var knownWorldTitleY: Int = 0

    private var addressBox: EditBox? = null
    private var revealButton: Button? = null
    private var connectButton: Button? = null
    private var addButton: Button? = null
    private var bottomButton: Button? = null

    // Progress-screen (autoInvite != null) layout anchors, computed in init().
    private var progressTitleY: Int = 0
    private var progressInfoY: Int = 0
    private var progressStepsY: Int = 0
    private var progressMessageY: Int = 0

    private enum class JoinStep { CLOUD, MODS, CONNECT, DOWNLOAD, OPEN }

    /** Per-step state (STEP_*), updated from the worker thread and read in render(). */
    @Volatile
    private var stepStates: IntArray = IntArray(JoinStep.entries.size)

    @Volatile
    private var hostKnown: Boolean = false

    /** Current holder name from the lease; null means nobody (host_none), meaningless until hostKnown. */
    @Volatile
    private var hostName: String? = null

    /** True once the decision is to host: the host step text and DOWNLOAD/OPEN steps apply. */
    @Volatile
    private var hostDecision: Boolean = false

    @Volatile
    private var downloadDone: Long = 0L

    @Volatile
    private var downloadTotal: Long = 0L

    @Volatile
    private var failedPermanently: Boolean = false

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var connectingP2pClient: P2pClient? = null

    override fun init() {
        if (autoInvite != null && !autoStarted) {
            autoStarted = true
            Minecraft.getInstance().execute { startInviteConnect(autoInvite) }
        }
        if (!busy) {
            closeActiveP2pIfDisconnected()
        }
        if (autoInvite != null) {
            initProgress()
            return
        }
        val left = width / 2 - COLUMN_WIDTH / 2
        val centerY = height / 2
        titleY = maxOf(20, centerY - 56)
        val boxY = centerY - 24
        val buttonsY = boxY + WIDGET_HEIGHT + 12
        val addButtonY = buttonsY + WIDGET_HEIGHT + 6
        statusY = addButtonY + WIDGET_HEIGHT + 12

        val boxWidth = COLUMN_WIDTH - INVITE_BUTTON_WIDTH - 4
        val box = EditBox(
            font,
            left,
            boxY,
            boxWidth,
            WIDGET_HEIGHT,
            Component.translatable("permalan.join.hint"),
        )
        box.setMaxLength(4096)
        box.setHint(Component.translatable("permalan.join.hint"))
        // The invite is a secret (anyone with it can join): show only its "permalan1:" prefix unless
        // the player turns the reveal toggle on.
        box.textFormatter { visible, firstIndex ->
            net.minecraft.util.FormattedCharSequence.forward(
                dev.hopline.client.InviteFields.maskedInvite(visible, firstIndex, box.value),
                net.minecraft.network.chat.Style.EMPTY,
            )
        }
        box.value = addressText
        box.setEditable(!busy)
        box.setResponder { text ->
            addressText = text
            connectButton?.active = !busy && text.isNotBlank()
            addButton?.active = !busy && text.isNotBlank()
        }
        addRenderableWidget(box)
        addressBox = box
        val revealBtn = Button.builder(revealToggleLabel()) { btn ->
            dev.hopline.client.InviteFields.revealInvites = !dev.hopline.client.InviteFields.revealInvites
            btn.message = revealToggleLabel()
        }.bounds(left + boxWidth + 4, boxY, INVITE_BUTTON_WIDTH, WIDGET_HEIGHT)
            .tooltip(Tooltip.create(Component.translatable("permalan.serverlist.reveal_tooltip")))
            .build()
        revealButton = revealBtn
        addRenderableWidget(revealBtn)
        if (!busy) {
            setInitialFocus(box)
        }

        val halfWidth = (COLUMN_WIDTH - 10) / 2
        val connectBtn = Button.builder(Component.translatable("permalan.join.connect")) {
            startConnect()
        }.bounds(left, buttonsY, halfWidth, WIDGET_HEIGHT).build()
        connectBtn.active = !busy && addressText.isNotBlank()
        connectButton = connectBtn
        addRenderableWidget(connectBtn)

        addRenderableWidget(
            Button.builder(Component.translatable("gui.cancel")) {
                onClose()
            }.bounds(left + COLUMN_WIDTH - halfWidth, buttonsY, halfWidth, WIDGET_HEIGHT).build(),
        )

        val addBtn = Button.builder(Component.translatable("permalan.serverlist.add_button")) {
            val input = addressText.trim()
            val valid = InviteCodec.decode(input) != null
            status = dev.hopline.client.InviteFields.addToList(Minecraft.getInstance(), addressText, parent)
            statusColor = if (valid) COLOR_SUCCESS else COLOR_NORMAL
        }.bounds(left, addButtonY, COLUMN_WIDTH, WIDGET_HEIGHT).build()
        addBtn.active = !busy && addressText.isNotBlank()
        addButton = addBtn
        addRenderableWidget(addBtn)

        knownWorldsShown = false
        if (!busy) {
            val known = PermaLanClient.store.knownRemoteWorlds().take(MAX_KNOWN_WORLDS)
            if (known.isNotEmpty()) {
                knownWorldsShown = true
                knownWorldTitleY = statusY + WIDGET_HEIGHT + 16
                val knownLeft = width / 2 - KNOWN_WORLD_WIDTH / 2
                var knownY = knownWorldTitleY + font.lineHeight + 6
                for ((levelId, _) in known) {
                    val displayName = displayNameFor(levelId)
                    addRenderableWidget(
                        Button.builder(Component.literal(displayName)) {
                            val invite = PermaLanClient.store.inviteFor(levelId, displayName) ?: return@builder
                            pendingLocalLevelId = levelId
                            startInviteConnect(invite)
                        }.bounds(knownLeft, knownY, KNOWN_WORLD_WIDTH, WIDGET_HEIGHT).build(),
                    )
                    knownY += KNOWN_WORLD_SPACING
                }
            }
        }
    }

    private fun initProgress() {
        val lineHeight = font.lineHeight + 2
        val left = width / 2 - PROGRESS_WIDTH / 2
        // Offsets from the title, so the whole panel can be centred on its real height.
        val infoOffset = font.lineHeight + 10
        val stepsOffset = infoOffset + lineHeight * 2 + 10
        // Reserve room for every step plus the download bar so widget positions do not jump when
        // the decision switches to hosting.
        val barBlockHeight = BAR_HEIGHT + 4 + font.lineHeight + 2
        val messageOffset = stepsOffset + JoinStep.entries.size * lineHeight + barBlockHeight + 6
        // At least one line: the panel must not move when the first status arrives.
        val buttonOffset = messageOffset + maxOf(1, progressMessageLines()) * lineHeight + 12
        val top = progressPanelTop(height, buttonOffset + WIDGET_HEIGHT)
        progressTitleY = top
        progressInfoY = top + infoOffset
        progressStepsY = top + stepsOffset
        progressMessageY = top + messageOffset
        val bottomY = top + buttonOffset

        val bottom = Button.builder(
            Component.translatable(if (failedPermanently) "gui.back" else "gui.cancel"),
        ) {
            onClose()
        }.bounds(left, bottomY, PROGRESS_WIDTH, WIDGET_HEIGHT).build()
        bottomButton = bottom
        addRenderableWidget(bottom)
    }

    private fun progressMessageLines(): Int {
        val st = status ?: return 0
        return font.split(st, PROGRESS_WIDTH).size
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
        if (InputCodes.isEnter(keyCode) && !busy && addressText.isNotBlank()) {
            startConnect()
            return true
        }
        return false
    }

    //? if >=1.20.2 {
    override fun renderBackground(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.renderBackground(guiGraphics, mouseX, mouseY, partialTick)
    //?} else {
    /*override fun renderBackground(guiGraphics: GuiGraphics) {
        super.renderBackground(guiGraphics)
    *///?}
        if (autoInvite == null) return
        // Modpacks often use bright title-screen panoramas: keep the progress readable on any of them.
        val left = width / 2 - PROGRESS_WIDTH / 2 - PANEL_PADDING
        val right = width / 2 + PROGRESS_WIDTH / 2 + PANEL_PADDING
        val top = progressTitleY - PANEL_PADDING
        val bottom = (bottomButton?.let { it.y + it.height } ?: (progressMessageY + 40)) + PANEL_PADDING
        guiGraphics.fill(left, top, right, bottom, PANEL_FILL)
        guiGraphics.renderOutline(left, top, right - left, bottom - top, PANEL_BORDER)
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        //? if <1.20.2
        /*renderBackground(guiGraphics)*/
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        if (autoInvite != null) {
            renderProgress(guiGraphics)
            return
        }
        val centerX = width / 2
        val lineHeight = font.lineHeight + 2

        guiGraphics.drawCenteredString(font, title, centerX, titleY, 0xFFFFFFFF.toInt())

        val st = status
        if (st != null) {
            MultiLineLabel.create(font, colored(st, statusColor), COLUMN_WIDTH)
                .drawCentered(guiGraphics, centerX, statusY, lineHeight)
        }

        if (knownWorldsShown) {
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("permalan.join.known_worlds"),
                centerX,
                knownWorldTitleY,
                0xFFFFFFFF.toInt(),
            )
        }
    }

    private fun renderProgress(guiGraphics: GuiGraphics) {
        val invite = autoInvite ?: return
        val centerX = width / 2
        val left = centerX - PROGRESS_WIDTH / 2
        val lineHeight = font.lineHeight + 2

        guiGraphics.drawCenteredString(
            font,
            Component.translatable("permalan.joinui.title", invite.name),
            centerX,
            progressTitleY,
            0xFFFFFFFF.toInt(),
        )

        var y = progressInfoY
        drawInfoRow(guiGraphics, centerX, y, Component.translatable("permalan.joinui.host_label"), hostValue())
        y += lineHeight
        drawInfoRow(
            guiGraphics,
            centerX,
            y,
            Component.translatable("permalan.joinui.cloud_label"),
            Component.literal(providerLabel(invite.provider)),
        )

        y = progressStepsY
        val states = stepStates
        val dots = ".".repeat(((System.currentTimeMillis() / DOT_PERIOD_MS) % 3L).toInt() + 1)
        val markerCol = font.width("...") + 4
        val hosting = hostDecision
        val visibleSteps = if (hosting) JoinStep.entries else HOSTLESS_STEPS
        fun stepLabel(step: JoinStep): Component = when (step) {
            JoinStep.CLOUD -> Component.translatable("permalan.joinui.step.cloud")
            JoinStep.MODS -> Component.translatable("permalan.joinui.step.mods")
            JoinStep.CONNECT -> if (hosting) {
                Component.translatable("permalan.joinui.step.host")
            } else {
                Component.translatable("permalan.joinui.step.connect", hostName ?: "…")
            }
            JoinStep.DOWNLOAD -> Component.translatable("permalan.joinui.step.download")
            JoinStep.OPEN -> Component.translatable("permalan.joinui.step.open")
        }
        // Centre the step list as a block; at the bar's left edge it looked left-aligned in narrow windows.
        val stepsWidth = markerCol + visibleSteps.maxOf { font.width(stepLabel(it)) }
        val stepsLeft = centerX - stepsWidth / 2
        for (step in visibleSteps) {
            val state = states[step.ordinal]
            val marker = when (state) {
                STEP_DONE -> "✔"
                STEP_ACTIVE -> dots
                STEP_FAILED -> "✖"
                else -> "·"
            }
            val markerColor = when (state) {
                STEP_DONE -> COLOR_STEP_DONE
                STEP_ACTIVE -> COLOR_STEP_ACTIVE
                STEP_FAILED -> COLOR_STEP_FAILED
                else -> COLOR_STEP_PENDING
            }
            val textColor = when (state) {
                STEP_DONE, STEP_ACTIVE -> 0xFFFFFFFF.toInt()
                STEP_FAILED -> COLOR_STEP_FAILED
                else -> 0xFFA0A0A0.toInt()
            }
            val label = stepLabel(step)
            guiGraphics.drawString(font, marker, stepsLeft, y, markerColor, false)
            guiGraphics.drawString(font, label, stepsLeft + markerCol, y, textColor, false)
            y += lineHeight
            if (step == JoinStep.DOWNLOAD && state == STEP_ACTIVE) {
                y = renderDownloadBar(guiGraphics, left, centerX, y)
            }
        }

        val st = status
        if (st != null) {
            var messageY = progressMessageY
            for (line in font.split(st, PROGRESS_WIDTH)) {
                guiGraphics.drawString(font, line, centerX - font.width(line) / 2, messageY, statusColor)
                messageY += lineHeight
            }
        }
    }

    private fun drawInfoRow(guiGraphics: GuiGraphics, centerX: Int, y: Int, label: Component, value: Component) {
        val labelWidth = font.width(label)
        val valueWidth = font.width(value)
        val startX = centerX - (labelWidth + INFO_GAP + valueWidth) / 2
        guiGraphics.drawString(font, label, startX, y, COLOR_INFO_LABEL, false)
        guiGraphics.drawString(font, value, startX + labelWidth + INFO_GAP, y, 0xFFFFFFFF.toInt(), false)
    }

    private fun renderDownloadBar(guiGraphics: GuiGraphics, left: Int, centerX: Int, top: Int): Int {
        guiGraphics.fill(left, top, left + PROGRESS_WIDTH, top + BAR_HEIGHT, COLOR_BAR_BG)
        val total = downloadTotal
        val done = downloadDone
        if (total > 0L) {
            val filled = (PROGRESS_WIDTH.toLong() * done.coerceIn(0L, total) / total).toInt()
                .coerceIn(0, PROGRESS_WIDTH)
            if (filled > 0) {
                guiGraphics.fill(left, top, left + filled, top + BAR_HEIGHT, COLOR_BAR_FILL)
            }
        }
        var y = top + BAR_HEIGHT + 4
        val text = if (total <= 0L) {
            Component.translatable("permalan.joinui.download_preparing")
        } else {
            Component.translatable("permalan.joinui.download_mb", mb(done), mb(total))
        }
        guiGraphics.drawCenteredString(font, text, centerX, y, 0xFFFFFFFF.toInt())
        y += font.lineHeight + 2
        return y
    }

    private fun hostValue(): Component {
        if (!hostKnown) return Component.literal("…")
        val name = hostName
        return if (name != null) Component.literal(name) else Component.translatable("permalan.joinui.host_none")
    }

    override fun onClose() {
        if (busy) {
            attemptId++
            busy = false
            connectingP2pClient?.close()
            connectingP2pClient = null
            workerThread?.interrupt()
            workerThread = null
        }
        Minecraft.getInstance().show(parent)
    }

    private fun startConnect() {
        pendingLocalLevelId = null
        val input = addressText.trim()
        if (input.isEmpty() || busy) return

        val invite = InviteCodec.decode(input)
        if (invite != null) {
            startInviteConnect(invite)
            return
        }
        if (input.startsWith(InviteCodec.PREFIX, ignoreCase = true)) {
            status = Component.translatable("permalan.join.invalid")
            statusColor = COLOR_ERROR
            return
        }

        if (!isServerAddress(input)) {
            status = Component.translatable("permalan.join.failed", "Invalid address")
            statusColor = COLOR_ERROR
            return
        }
        val mc = Minecraft.getInstance()
        val addr = ServerAddress.parseString(input)
        dev.hopline.compat.connectToServer(
            parent ?: this,
            mc,
            addr,
            dev.hopline.compat.otherServerData("PermaLAN", input),
        )
    }

    private fun startInviteConnect(invite: Invite) {
        if (GboxesJoin.needsPicker(invite)) {
            // A gboxes world needs the player's own Google account first (Google Picker): no account
            // is stored here; the picker signs in once and then restarts this same join.
            val back: Screen? = if (autoInvite != null) parent else this
            Minecraft.getInstance().show(
                GboxesPickerScreen(back, invite) { _ ->
                    Minecraft.getInstance().show(JoinPermaLanScreen(parent, invite, localLevelId))
                },
            )
            return
        }
        closeActiveP2p()
        val mc = Minecraft.getInstance()
        val myAttempt = ++attemptId
        busy = true
        status = Component.translatable("permalan.join.reading")
        statusColor = COLOR_NORMAL
        failedPermanently = false
        hostKnown = false
        hostName = null
        hostDecision = false
        downloadDone = 0L
        downloadTotal = 0L
        stepStates = IntArray(JoinStep.entries.size)
        setStep(JoinStep.CLOUD, STEP_ACTIVE)
        rebuildWidgets()

        val thread = Thread({
            try {
                runInviteJoin(mc, myAttempt, invite)
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                if (isCancelled(myAttempt)) {
                    return@Thread
                }
                // DriveProblems already logged the WARN once for this occurrence, with the failure code.
                if (DriveProblems.isBrokerDown(e)) {
                    mc.execute {
                        if (attemptId != myAttempt) return@execute
                        busy = false
                        workerThread = null
                        mc.show(
                            DriveBrokerDownScreen(parent, localLevelId, invite.cloudId) {
                                mc.show(JoinPermaLanScreen(parent, invite, localLevelId))
                            },
                        )
                    }
                    return@Thread
                }
                if (DriveProblems.failureOf(e) == DriveFailure.SIGN_IN_AGAIN) {
                    PermaLan.LOG.warn("Failed to join via PermaLAN invite: cloud sign-in required again")
                    failWithComponent(mc, myAttempt, Component.translatable("permalan.drive.signin_again"))
                    return@Thread
                }
                PermaLan.LOG.warn("Failed to join via PermaLAN invite: {}", e.javaClass.simpleName)
                failOnClient(mc, myAttempt, e.message ?: e.javaClass.simpleName)
            }
        }, "PermaLAN-Invite-Join").apply { isDaemon = true }
        workerThread = thread
        thread.start()
    }

    /**
     * What the steps of [runInviteJoin]'s decision loop share. Only the worker thread touches it;
     * the vars are the locals the old single-function loop mutated across iterations.
     */
    private class JoinLoopState(
        val mc: Minecraft,
        val myAttempt: Int,
        val invite: Invite,
        val store: dev.permalan.config.PermaLanStore,
        val account: dev.permalan.config.CloudAccount,
        val backend: dev.permalan.cloud.StorageBackend,
        val self: Holder,
        val leaseManager: LeaseManager,
        var leaseStatus: LeaseStatus,
        var decision: JoinDecision,
        val handoffStartMs: Long,
    ) {
        var waitHostStartMs: Long? = null
        var unreachableWaitStartMs: Long? = null
        var lastConnectAttemptMs = 0L
        /** The routes the last connect attempt tried; new ones (a P2P offer published late) are tried at once. */
        var lastTriedTransports: List<dev.permalan.lease.Transport> = emptyList()
    }

    /** Result of one [connectOnce]: stop the join, or the host was unreachable (with the transport's reason). */
    private sealed class ConnectAttempt {
        object Stop : ConnectAttempt()
        class Unreachable(val failure: Component?) : ConnectAttempt()
    }

    private fun runInviteJoin(mc: Minecraft, myAttempt: Int, invite: Invite) {
        val label = providerLabel(invite.provider)
        val store = PermaLanClient.store
        val account = if (invite.provider == BoxWorld.PROVIDER) {
            // The friend's own Google account, stored once by GboxesPickerScreen: a gboxes invite
            // carries no token, so never save a blank-token invite account here.
            GboxesJoin.accountFor(invite)
                ?: throw IOException("gboxes: no Google account for this world yet (picker sign-in missing)")
        } else {
            store.addInviteAccount(invite.provider, invite.appKey, invite.refreshToken, label)
        }
        store.rememberGuestWorld(invite.cloudId, account.id)
        invite.creatorKey?.let { store.authority.learnCreatorKey(invite.cloudId, it) }
        val backend = Backends.forWorld(account, invite.cloudId)
        // The world may have been moved by another client since it was first opened.
        runCatching { backend.recheckRedirect() }
        // volumes.json is read while the lease and server time are fetched, not after.
        java.util.concurrent.CompletableFuture.runAsync { runCatching { backend.preload() } }
        val self = SelfHolder.of(mc)
        val leaseManager = LeaseManager(backend, "worlds/${invite.cloudId}/lease.json", self)

        // Lease, server time and mods.json are independent: fetch them at the same time.
        dev.permalan.mods.ModCheck.prefetch(backend, invite.cloudId)
        val serverTimeFuture = java.util.concurrent.CompletableFuture.supplyAsync { backend.serverTimeMillis() }
        val leaseStatus = leaseManager.status()
        setStep(JoinStep.CLOUD, STEP_DONE)
        updateHostFromLease(leaseStatus)
        val decision = JoinPlanner.decide(leaseStatus, self, serverTimeFuture.join())
        val handoffStartMs = System.currentTimeMillis()
        val state = JoinLoopState(
            mc, myAttempt, invite, store, account, backend, self, leaseManager,
            leaseStatus, decision, handoffStartMs,
        )

        // Each step returns false when the join is over (done, failed or cancelled), true to poll again.
        while (true) {
            if (isCancelled(myAttempt)) return
            val keepGoing = when (val current = state.decision) {
                is JoinDecision.WaitHandoff -> handleWaitHandoff(state)
                is JoinDecision.WaitHost -> handleWaitHost(state, current)
                is JoinDecision.Connect -> handleConnect(state, current)
                is JoinDecision.SameIdentity -> {
                    PermaLan.LOG.warn("Not joining: {} hosts from another PC with our own player id", current.holderName)
                    failWithComponent(mc, myAttempt, Component.translatable("permalan.join.same_identity", current.holderName))
                    false
                }
                is JoinDecision.Host, is JoinDecision.HostedBySelf -> hostFromInvite(state)
            }
            if (!keepGoing) return
            if (isCancelled(myAttempt)) return
            state.leaseStatus = leaseManager.status()
            updateHostFromLease(state.leaseStatus)
            state.decision = JoinPlanner.decide(state.leaseStatus, self, backend.serverTimeMillis())
        }
    }

    /** Another player is handing the world over: wait, up to [HANDOFF_TIMEOUT_MS]. False to stop. */
    private fun handleWaitHandoff(state: JoinLoopState): Boolean {
        val mc = state.mc
        val myAttempt = state.myAttempt
        setStatusOnClient(mc, myAttempt, Component.translatable("permalan.join.handoff"))
        if (System.currentTimeMillis() - state.handoffStartMs >= HANDOFF_TIMEOUT_MS) {
            failOnClient(mc, myAttempt, "Handoff timed out")
            return false
        }
        Thread.sleep(HANDOFF_POLL_INTERVAL_MS)
        return true
    }

    /** The host holds the lease but is not reachable yet: wait for its routes, with timeouts. False to stop. */
    private fun handleWaitHost(state: JoinLoopState, decision: JoinDecision.WaitHost): Boolean {
        val mc = state.mc
        val myAttempt = state.myAttempt
        val startedAt = state.waitHostStartMs ?: System.currentTimeMillis().also { state.waitHostStartMs = it }
        hostName = decision.holderName
        hostKnown = true
        hostDecision = false
        setStep(JoinStep.CONNECT, STEP_ACTIVE)
        setStatusOnClient(
            mc,
            myAttempt,
            waitHostStatus(decision),
        )
        if (decision.noRoutes && System.currentTimeMillis() - startedAt >= NO_ROUTES_TIMEOUT_MS) {
            // The host is "hosting" in the cloud but never opened the world to the network:
            // waiting longer won't help, tell the player what the host must do.
            failWithComponent(
                mc,
                myAttempt,
                Component.translatable("permalan.join.host_no_routes", decision.holderName),
            )
            return false
        }
        if (System.currentTimeMillis() - startedAt >= WAIT_HOST_TIMEOUT_MS) {
            failWithComponent(
                mc,
                myAttempt,
                Component.translatable("permalan.join.wait_timeout", decision.holderName),
            )
            return false
        }
        Thread.sleep(WAIT_HOST_POLL_INTERVAL_MS)
        return true
    }

    /** Connects to the live host; if it is unreachable, waits for the lease to change. False to stop. */
    private fun handleConnect(state: JoinLoopState, decision: JoinDecision.Connect): Boolean {
        val mc = state.mc
        val myAttempt = state.myAttempt
        val failure = when (val attempt = connectOnce(state, decision)) {
            ConnectAttempt.Stop -> return false
            is ConnectAttempt.Unreachable -> attempt.failure
        }
        setStep(JoinStep.MODS, STEP_DONE)
        state.lastConnectAttemptMs = System.currentTimeMillis()
        state.lastTriedTransports = decision.transports
        val unreachable = failure ?: Component.translatable("permalan.join.unreachable", decision.holderName)
        setStep(JoinStep.CONNECT, STEP_FAILED)
        val waitingStartMs = state.unreachableWaitStartMs
            ?: System.currentTimeMillis().also { state.unreachableWaitStartMs = it }
        setStatusOnClient(
            mc,
            myAttempt,
            Component.translatable("permalan.join.unreachable_waiting", decision.holderName),
        )
        return pollUnreachable(state, unreachable, waitingStartMs)
    }

    /** One [JoinFlow.connect] attempt with the step updates around it. */
    private fun connectOnce(state: JoinLoopState, decision: JoinDecision.Connect): ConnectAttempt {
        val mc = state.mc
        val myAttempt = state.myAttempt
        val invite = state.invite
        val hostId = (state.leaseStatus as? LeaseStatus.Alive)?.lease?.holder?.id
        hostDecision = false
        hostName = decision.holderName
        hostKnown = true
        setStep(JoinStep.MODS, STEP_ACTIVE)
        setStep(JoinStep.CONNECT, STEP_ACTIVE)
        var failure: Component? = null
        var modsDeclined: Component? = null
        val connected = JoinFlow.connect(
            mc = mc,
            backend = state.backend,
            cloudId = invite.cloudId,
            accountId = state.account.id,
            worldName = invite.name,
            hostId = hostId,
            decision = decision,
            parentScreen = parent ?: this,
            isCancelled = { isCancelled(myAttempt) },
            onStatus = { comp ->
                // First status arrives after confirmMods: mods are done, connecting starts.
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.CONNECT, STEP_ACTIVE)
                setStatusOnClient(mc, myAttempt, comp)
            },
            onP2pClient = { client -> connectingP2pClient = client },
            onBeforeConnect = {
                busy = false
                workerThread = null
            },
            onFailure = { comp -> failure = comp },
            onModsDeclined = { comp -> modsDeclined = comp },
        )
        if (isCancelled(myAttempt)) return ConnectAttempt.Stop
        if (connected) {
            setStep(JoinStep.MODS, STEP_DONE)
            setStep(JoinStep.CONNECT, STEP_DONE)
            return ConnectAttempt.Stop
        }
        val declined = modsDeclined
        if (declined != null) {
            // The player stopped at the mod check: not "host unreachable", so no waiting loop.
            setStep(JoinStep.MODS, STEP_FAILED)
            setStep(JoinStep.CONNECT, STEP_PENDING)
            failWithComponent(mc, myAttempt, declined)
            return ConnectAttempt.Stop
        }
        return ConnectAttempt.Unreachable(failure)
    }

    /**
     * The host's lease is alive but it did not answer. True when the decision changed or it is time
     * to retry the transports (the main loop takes over), false to stop.
     */
    private fun pollUnreachable(
        state: JoinLoopState,
        unreachable: Component,
        waitingStartMs: Long,
    ): Boolean {
        val mc = state.mc
        val myAttempt = state.myAttempt
        // The holder may have crashed while its lease is still alive: wait for the lease to
        // expire (then the main loop takes over as host), retrying the transports every 30 s.
        while (true) {
            val now = System.currentTimeMillis()
            if (now - waitingStartMs >= UNREACHABLE_WAIT_TIMEOUT_MS) {
                failWithComponent(mc, myAttempt, unreachable)
                return false
            }
            if (!sleepCancellable(myAttempt, UNREACHABLE_WAIT_POLL_INTERVAL_MS)) return false
            state.leaseStatus = state.leaseManager.status()
            updateHostFromLease(state.leaseStatus)
            val nextDecision = JoinPlanner.decide(state.leaseStatus, state.self, state.backend.serverTimeMillis())
            if (nextDecision !is JoinDecision.Connect) {
                // Host / HostedBySelf / SameIdentity / WaitHost / WaitHandoff: the main loop handles it.
                state.decision = nextDecision
                return true
            }
            val nowAfterPoll = System.currentTimeMillis()
            if (nowAfterPoll - waitingStartMs >= UNREACHABLE_WAIT_TIMEOUT_MS) {
                failWithComponent(mc, myAttempt, unreachable)
                return false
            }
            if (nextDecision.transports != state.lastTriedTransports) {
                // The host published different routes since the last attempt: typically its P2P
                // offer, a few seconds after it took over in a handoff. Try them now, not in 30 s.
                state.decision = nextDecision
                setStep(JoinStep.CONNECT, STEP_ACTIVE)
                return true
            }
            if (nowAfterPoll - state.lastConnectAttemptMs >= UNREACHABLE_WAIT_RETRY_INTERVAL_MS) {
                // The holder may still be alive but slow: retry the transports once more.
                state.decision = nextDecision
                setStep(JoinStep.CONNECT, STEP_ACTIVE)
                return true
            }
            setStatusOnClient(
                mc,
                myAttempt,
                Component.translatable("permalan.join.unreachable_waiting", nextDecision.holderName),
            )
        }
    }

    /**
     * No live host: open the local world (never uploaded) or download it and host it. True when
     * another player won the claim (the loop waits for them), false to stop.
     */
    private fun hostFromInvite(state: JoinLoopState): Boolean {
        val mc = state.mc
        val myAttempt = state.myAttempt
        val invite = state.invite
        val head = JoinFlow.extractHead(state.leaseStatus)
        // B48: a world reached from the server list carries no level id; if it was never uploaded,
        // fall back to this PC's local copy bound to the same cloud id so its creator can open it.
        val localLevel = localLevelId ?: pendingLocalLevelId
            ?: if (head == null) state.store.localLevelForCloud(invite.cloudId, mc.levelSource.baseDir) else null
        hostDecision = true
        downloadDone = 0L
        downloadTotal = 0L
        updateHostFromLease(state.leaseStatus)
        setStep(JoinStep.CONNECT, STEP_ACTIVE)
        if (head == null && localLevel != null) {
            // Never uploaded yet: open the local world as usual; opening to LAN does the first upload.
            mc.execute {
                if (isCancelled(myAttempt)) return@execute
                busy = false
                workerThread = null
                setStep(JoinStep.CONNECT, STEP_DONE)
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.OPEN, STEP_ACTIVE)
                PermaLanClient.allowOpenOnce(localLevel)
                // Open it to LAN once loaded: that starts the host session and the first upload (B48).
                PermaLanClient.requestAutoPublish(localLevel)
                mc.openLocalWorld(localLevel, parent) { mc.show(parent) }
            }
            return false
        }
        if (head == null) {
            // Nothing in the cloud yet and no local copy here: the creator has to open the world once.
            // Fail on the connect step (active now), not on the mod check.
            failWithComponent(mc, myAttempt, Component.translatable("permalan.join.empty_world"))
            return false
        }
        setStep(JoinStep.MODS, STEP_ACTIVE)
        val result = JoinFlow.host(
            mc = mc,
            store = state.store,
            accountId = state.account.id,
            backend = state.backend,
            cloudId = invite.cloudId,
            worldName = invite.name,
            head = head,
            fallbackScreen = this,
            isCancelled = { isCancelled(myAttempt) },
            onStatus = { comp ->
                // First status arrives after the mod check and the lease claim: download next.
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.CONNECT, STEP_DONE)
                setStep(JoinStep.DOWNLOAD, STEP_ACTIVE)
                setStatusOnClient(mc, myAttempt, comp)
            },
            onBeforeOpen = {
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.CONNECT, STEP_DONE)
                setStep(JoinStep.DOWNLOAD, STEP_DONE)
                setStep(JoinStep.OPEN, STEP_ACTIVE)
                statusColor = COLOR_NORMAL
                busy = false
                workerThread = null
            },
            onFailure = { comp -> failWithComponent(mc, myAttempt, comp) },
            onProgress = { done, total ->
                downloadTotal = total
                downloadDone = done
                setStep(JoinStep.DOWNLOAD, STEP_ACTIVE)
            },
        )
        if (isCancelled(myAttempt)) return false
        when (result) {
            HostResult.Started -> {
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.CONNECT, STEP_DONE)
                setStep(JoinStep.DOWNLOAD, STEP_DONE)
                setStep(JoinStep.OPEN, STEP_ACTIVE)
                return false
            }
            HostResult.Failed -> return false
            is HostResult.LostClaim -> {
                hostDecision = false
                setStep(JoinStep.MODS, STEP_DONE)
                setStep(JoinStep.DOWNLOAD, STEP_PENDING)
                setStep(JoinStep.OPEN, STEP_PENDING)
                hostName = result.holderName
                hostKnown = true
                state.waitHostStartMs = state.waitHostStartMs ?: System.currentTimeMillis()
                state.decision = JoinDecision.WaitHost(result.holderName)
            }
        }
        return true
    }

    private fun isCancelled(myAttempt: Int): Boolean =
        attemptId != myAttempt || Thread.currentThread().isInterrupted

    /** Sleeps up to [totalMillis] in small steps so Cancel stays responsive; false if cancelled. */
    private fun sleepCancellable(myAttempt: Int, totalMillis: Long): Boolean {
        var remaining = totalMillis
        while (remaining > 0) {
            if (isCancelled(myAttempt)) return false
            val step = minOf(remaining, SLEEP_STEP_MS)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
            remaining -= step
        }
        return !isCancelled(myAttempt)
    }

    private fun setStatusOnClient(mc: Minecraft, myAttempt: Int, component: Component) {
        mc.execute {
            if (attemptId == myAttempt) {
                val progressMode = autoInvite != null
                val oldLines = if (progressMode) progressMessageLines() else 0
                status = component
                statusColor = COLOR_NORMAL
                if (progressMode && oldLines != progressMessageLines()) {
                    rebuildWidgets()
                }
            }
        }
    }

    private fun failOnClient(mc: Minecraft, myAttempt: Int, reason: String) {
        failWithComponent(mc, myAttempt, Component.translatable("permalan.join.failed", reason))
    }

    private fun failWithComponent(
        mc: Minecraft,
        myAttempt: Int,
        component: Component,
    ) {
        mc.execute {
            if (attemptId != myAttempt) return@execute
            busy = false
            workerThread = null
            markActiveStepFailed()
            failedPermanently = true
            status = component
            statusColor = COLOR_ERROR
            rebuildWidgets()
        }
    }

    private fun setStep(step: JoinStep, state: Int) {
        val cur = stepStates
        if (cur[step.ordinal] == state) return
        val next = cur.copyOf()
        next[step.ordinal] = state
        stepStates = next
    }

    /** Marks the first in-progress step as failed and resets any later in-progress steps to pending. */
    private fun markActiveStepFailed() {
        var seen = false
        val next = stepStates.copyOf()
        for (i in next.indices) {
            if (next[i] == STEP_ACTIVE) {
                next[i] = if (seen) STEP_PENDING else STEP_FAILED
                seen = true
            }
        }
        stepStates = next
    }

    /** Status text while waiting for the host, showing what the host is doing when the lease says so. */
    private fun waitHostStatus(decision: JoinDecision.WaitHost): Component = when (decision.startPhase) {
        "downloading" -> Component.translatable(
            "permalan.join.wait_host.downloading",
            decision.holderName,
            (decision.startProgress ?: 0).toString(),
        )
        "confirming" -> Component.translatable("permalan.join.wait_host.confirming", decision.holderName)
        "opening" -> Component.translatable("permalan.join.wait_host.opening", decision.holderName)
        LeaseManager.PHASE_CLOSING -> if (decision.startProgress != null) {
            Component.translatable(
                "permalan.join.wait_host.host_saving",
                decision.holderName,
                decision.startProgress.toString(),
            )
        } else {
            Component.translatable("permalan.join.wait_host.host_saving_noprogress", decision.holderName)
        }
        else -> Component.translatable("permalan.join.waiting_host", decision.holderName)
    }

    private fun updateHostFromLease(status: LeaseStatus) {
        hostName = when (status) {
            is LeaseStatus.Alive -> status.lease.holder?.name
            is LeaseStatus.Handoff -> status.lease.holder?.name
            is LeaseStatus.Idle, is LeaseStatus.Absent, is LeaseStatus.Expired -> null
        }
        hostKnown = true
    }

    private fun providerLabel(provider: String): String = when (provider) {
        "gdrive" -> "Google Drive"
        "gscript" -> "Google Drive"
        "gboxes" -> "Google Drive"
        "dropbox" -> "Dropbox"
        else -> provider
    }

    private fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))

    private fun revealToggleLabel(): Component = Component.translatable(
        if (dev.hopline.client.InviteFields.revealInvites) "permalan.serverlist.hide" else "permalan.serverlist.show",
    )

    private fun displayNameFor(levelId: String): String =
        levelId.removePrefix("PermaLAN-").replace(Regex("-[0-9a-fA-F]{8}$"), "").replace('_', ' ')

    companion object {
        private const val INVITE_BUTTON_WIDTH = 44
        private const val COLUMN_WIDTH = 310
        private const val PROGRESS_WIDTH = 300
        private const val PANEL_PADDING = 10

        /** Title Y that centres a panel of [contentHeight] on the screen; if it does not fit, the panel starts at the top edge. */
        internal fun progressPanelTop(screenHeight: Int, contentHeight: Int): Int =
            maxOf(PANEL_PADDING, (screenHeight - contentHeight) / 2)
        private const val PANEL_FILL = 0xD0101418.toInt()
        private const val PANEL_BORDER = HoplineUi.PANEL_BORDER
        private const val BAR_HEIGHT = 5
        private const val INFO_GAP = 6
        private const val DOT_PERIOD_MS = 400L
        private const val STEP_PENDING = 0
        private const val STEP_ACTIVE = 1
        private const val STEP_DONE = 2
        private const val STEP_FAILED = 3
        private const val COLOR_STEP_DONE = HoplineScreen.GOOD
        private const val COLOR_STEP_ACTIVE = HoplineScreen.AMBER
        private const val COLOR_STEP_FAILED = HoplineScreen.ERROR
        private const val COLOR_STEP_PENDING = HoplineUi.GRAY
        private const val COLOR_INFO_LABEL = HoplineScreen.MUTED
        private const val COLOR_BAR_BG = 0xFF333333.toInt()
        private const val COLOR_BAR_FILL = HoplineScreen.GOOD
        private val HOSTLESS_STEPS = listOf(JoinStep.CLOUD, JoinStep.MODS, JoinStep.CONNECT)
        private const val WIDGET_HEIGHT = 20
        private const val MAX_KNOWN_WORLDS = 5
        private const val KNOWN_WORLD_WIDTH = 200
        private const val KNOWN_WORLD_SPACING = 24
        private const val HANDOFF_POLL_INTERVAL_MS = 5_000L
        private const val HANDOFF_TIMEOUT_MS = 90_000L
        private const val WAIT_HOST_POLL_INTERVAL_MS = 1_500L
        private const val WAIT_HOST_TIMEOUT_MS = 600_000L
        private const val NO_ROUTES_TIMEOUT_MS = 60_000L
        private const val UNREACHABLE_WAIT_POLL_INTERVAL_MS = 5_000L
        private const val UNREACHABLE_WAIT_RETRY_INTERVAL_MS = 30_000L
        private const val UNREACHABLE_WAIT_TIMEOUT_MS = 180_000L
        private const val SLEEP_STEP_MS = 500L
        private const val COLOR_NORMAL = HoplineScreen.TEXT
        private const val COLOR_SUCCESS = HoplineUi.SUCCESS
        private const val COLOR_ERROR = HoplineScreen.ERROR

        @JvmStatic
        fun closeActiveP2pIfDisconnected() {
            JoinFlow.closeActiveP2pIfDisconnected()
        }

        @JvmStatic
        fun closeActiveP2p() {
            JoinFlow.closeActiveP2p()
        }
    }
}
