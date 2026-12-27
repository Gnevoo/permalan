// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.currentScreen
import dev.hopline.client.ui.CachedLabel
import dev.hopline.compat.show
import dev.hopline.compat.colored
import dev.hopline.compat.drawCentered
import dev.permalan.PermaLan
import dev.permalan.cloud.Backends
import dev.permalan.join.HandoffElection
import dev.permalan.join.HandoffOutcome
import dev.permalan.join.HandoffStatus
import dev.permalan.lease.Holder
import dev.permalan.lease.LeaseManager
import dev.permalan.lease.LeaseState
import dev.permalan.lease.LeaseStatus
import dev.hopline.p2p.P2pClient
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.MultiLineLabel
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component

class HandoffScreen(
    private val activeJoin: ActiveJoin.Session,
    /** The host closed its server ("Server closed"): not a drop, so no host-online check and no rejoin. */
    private val hostClosedServer: Boolean = false,
    /** The player is already on the way back into the world: nothing to ask. */
    private val resume: Boolean = false,
) : HoplineScreen(Component.translatable("permalan.handoff.title")) {

    private enum class Phase { PROMPT, RUNNING, FAILED }

    private var phase: Phase = Phase.PROMPT
    // Bumped on the client thread, compared by worker threads to drop stale attempts.
    @Volatile
    private var attemptId: Int = 0
    private var status: Component = Component.translatable("permalan.handoff.question")
    private var statusColor: Int = COLOR_NORMAL

    /** Heading drawn above the status: the title, or a more precise one while checking/reconnecting. */
    @Volatile
    private var heading: Component = title

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var connectingP2pClient: P2pClient? = null

    @Volatile
    private var hostCheckStarted = hostClosedServer || resume

    override fun shouldCloseOnEsc(): Boolean = false

    override fun init() {
        if (resume && attemptId == 0) return startElection()
        val centerX = width / 2
        val centerY = height / 2
        val buttonsY = centerY + 18

        when (phase) {
            Phase.PROMPT -> {
                if (!hostCheckStarted) {
                    hostCheckStarted = true
                    val mc = Minecraft.getInstance()
                    status = Component.translatable("permalan.handoff.checking_host")
                    heading = Component.translatable("permalan.handoff.title_lost")
                    val self = Holder(mc.user.profileId.toString(), activeJoin.selfName)
                    Thread({
                        try {
                            val account = PermaLanClient.store.account(activeJoin.accountId)
                            if (account == null) {
                                restoreQuestionOnClient(mc)
                                return@Thread
                            }
                            val backend = Backends.forWorld(account, activeJoin.cloudId)
                            val leaseStatus = LeaseManager(
                                backend,
                                "worlds/${activeJoin.cloudId}/lease.json",
                                self,
                            ).status()
                            val hostStillOnline = leaseStatus is LeaseStatus.Alive &&
                                leaseStatus.lease.state == LeaseState.HOSTING &&
                                leaseStatus.lease.holder?.id == activeJoin.hostId &&
                                leaseStatus.lease.transports.isNotEmpty()
                            mc.execute {
                                // Only while this prompt is still on screen (not after No / quit to title).
                                if (phase == Phase.PROMPT && mc.currentScreen === this@HandoffScreen) {
                                    if (hostStillOnline) {
                                        startElection(rejoinImmediately = true)
                                    } else {
                                        status = Component.translatable("permalan.handoff.question")
                                        heading = title
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            PermaLan.LOG.warn("Host check failed: {}", e.javaClass.simpleName)
                            restoreQuestionOnClient(mc)
                        }
                    }, "PermaLAN-HostCheck").apply { isDaemon = true }.start()
                }
                val totalWidth = BUTTON_WIDTH * 2 + BUTTON_GAP
                val startX = centerX - totalWidth / 2
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.handoff.yes")) {
                        startElection()
                    }.bounds(startX, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
                )
                addRenderableWidget(
                    Button.builder(Component.translatable("permalan.handoff.no")) {
                        quitToTitle()
                    }.bounds(startX + BUTTON_WIDTH + BUTTON_GAP, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
                )
            }
            Phase.RUNNING -> {
                addRenderableWidget(
                    Button.builder(Component.translatable("gui.cancel")) {
                        quitToTitle()
                    }.bounds(centerX - BUTTON_WIDTH / 2, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
                )
            }
            Phase.FAILED -> {
                addRenderableWidget(
                    Button.builder(Component.translatable("gui.back")) {
                        quitToTitle()
                    }.bounds(centerX - BUTTON_WIDTH / 2, buttonsY, BUTTON_WIDTH, BUTTON_HEIGHT).build(),
                )
            }
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        val centerX = width / 2
        val centerY = height / 2
        val lineHeight = font.lineHeight + 2

        guiGraphics.drawCenteredString(font, heading, centerX, maxOf(20, centerY - 46), COLOR_NORMAL)
        statusLabel.get(status, statusColor, MAX_TEXT_WIDTH) {
            MultiLineLabel.create(font, colored(status, statusColor), MAX_TEXT_WIDTH)
        }.drawCentered(guiGraphics, centerX, centerY - 18, lineHeight)
    }

    private val statusLabel = CachedLabel()

    private fun startElection(rejoinImmediately: Boolean = false) {
        if (phase == Phase.RUNNING) return
        val mc = Minecraft.getInstance()
        val myAttempt = ++attemptId
        phase = Phase.RUNNING
        if (rejoinImmediately) {
            status = Component.translatable("permalan.handoff.rejoining")
            heading = Component.translatable("permalan.handoff.title_reconnecting")
        } else {
            status = Component.translatable("permalan.handoff.waiting_release")
            heading = title
        }
        statusColor = COLOR_NORMAL
        rebuildWidgets()

        val self = Holder(mc.user.profileId.toString(), activeJoin.selfName)

        val thread = Thread({
            var hostFailureReported = false
            try {
                val account = PermaLanClient.store.account(activeJoin.accountId)
                if (account == null) {
                    failWithComponent(mc, myAttempt, Component.translatable("permalan.handoff.failed", "Account not found"))
                    return@Thread
                }
                val backend = Backends.forWorld(account, activeJoin.cloudId)
                val outcome = HandoffElection.run(
                    backend = backend,
                    cloudId = activeJoin.cloudId,
                    self = self,
                    oldHolderId = activeJoin.hostId,
                    isCancelled = { isCancelled(myAttempt) },
                    onStatus = { st ->
                        val comp = when (st) {
                            is HandoffStatus.WaitingRelease -> {
                                heading = title
                                if (!st.hostName.isNullOrBlank()) {
                                    Component.translatable("permalan.handoff.waiting_release_named", st.hostName)
                                } else {
                                    Component.translatable("permalan.handoff.waiting_release")
                                }
                            }
                            is HandoffStatus.Rejoining -> {
                                heading = Component.translatable("permalan.handoff.title_reconnecting")
                                if (!st.hostName.isNullOrBlank()) {
                                    Component.translatable("permalan.handoff.rejoining_named", st.hostName)
                                } else {
                                    Component.translatable("permalan.handoff.rejoining")
                                }
                            }
                            is HandoffStatus.HostSaving -> {
                                heading = title
                                val name = st.hostName?.trim().orEmpty()
                                when {
                                    name.isEmpty() -> Component.translatable("permalan.handoff.waiting_release")
                                    st.progress != null ->
                                        Component.translatable("permalan.handoff.host_saving", name, st.progress.toString())
                                    else -> Component.translatable("permalan.handoff.host_saving_noprogress", name)
                                }
                            }
                            is HandoffStatus.Collecting -> Component.translatable("permalan.handoff.collecting")
                            is HandoffStatus.YouHost -> Component.translatable("permalan.handoff.you_host")
                            is HandoffStatus.WaitingHost -> Component.translatable("permalan.handoff.waiting_host", st.hostName)
                        }
                        setStatusOnClient(mc, myAttempt, comp)
                    },
                    onBecomeHost = { head ->
                        when (
                            JoinFlow.host(
                            mc = mc,
                            store = PermaLanClient.store,
                            accountId = activeJoin.accountId,
                            backend = backend,
                            cloudId = activeJoin.cloudId,
                            worldName = activeJoin.worldName,
                            head = head,
                            fallbackScreen = TitleScreen(),
                            isCancelled = { isCancelled(myAttempt) },
                            onStatus = { comp -> setStatusOnClient(mc, myAttempt, comp) },
                            onBeforeOpen = {
                                workerThread = null
                            },
                            onFailure = { comp ->
                                hostFailureReported = true
                                failWithComponent(mc, myAttempt, comp)
                            },
                            playedBefore = true,
                        )) {
                            HostResult.Started -> true
                            else -> false
                        }
                    },
                    onConnect = { newHostId, decision ->
                        JoinFlow.connect(
                            mc = mc,
                            backend = backend,
                            cloudId = activeJoin.cloudId,
                            accountId = activeJoin.accountId,
                            worldName = activeJoin.worldName,
                            hostId = newHostId,
                            decision = decision,
                            parentScreen = TitleScreen(),
                            isCancelled = { isCancelled(myAttempt) },
                            onStatus = { comp -> setStatusOnClient(mc, myAttempt, comp) },
                            onP2pClient = { client -> connectingP2pClient = client },
                            onBeforeConnect = {
                                workerThread = null
                            },
                            onFailure = { _ ->
                                // Wait/retry within the 90s takeover window in case P2P transport is still starting.
                            },
                            playedBefore = true,
                        )
                    },
                    rejoinImmediately = rejoinImmediately,
                )
                if (outcome is HandoffOutcome.Failed && !hostFailureReported && !isCancelled(myAttempt)) {
                    failWithComponent(
                        mc,
                        myAttempt,
                        Component.translatable("permalan.handoff.failed", outcome.reason),
                    )
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                if (!isCancelled(myAttempt)) {
                    PermaLan.LOG.warn("Handoff election failed: {}", e.javaClass.simpleName)
                    failWithComponent(
                        mc,
                        myAttempt,
                        Component.translatable("permalan.handoff.failed", e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }, "PermaLAN-Handoff").apply { isDaemon = true }
        workerThread = thread
        thread.start()
    }

    private fun restoreQuestionOnClient(mc: Minecraft) {
        mc.execute {
            if (phase == Phase.PROMPT && mc.currentScreen === this@HandoffScreen) {
                status = Component.translatable("permalan.handoff.question")
                heading = title
            }
        }
    }

    private fun quitToTitle() {
        attemptId++
        connectingP2pClient?.close()
        connectingP2pClient = null
        workerThread?.interrupt()
        workerThread = null
        JoinFlow.closeActiveP2p()
        ActiveJoin.clear()
        Minecraft.getInstance().show(TitleScreen())
    }

    private fun isCancelled(myAttempt: Int): Boolean =
        attemptId != myAttempt || Thread.currentThread().isInterrupted

    private fun setStatusOnClient(mc: Minecraft, myAttempt: Int, component: Component) {
        mc.execute {
            if (attemptId == myAttempt) {
                status = component
                statusColor = COLOR_NORMAL
            }
        }
    }

    private fun failWithComponent(mc: Minecraft, myAttempt: Int, component: Component) {
        mc.execute {
            if (attemptId != myAttempt) return@execute
            workerThread = null
            phase = Phase.FAILED
            status = component
            statusColor = COLOR_ERROR
            rebuildWidgets()
        }
    }

    companion object {
        private const val MAX_TEXT_WIDTH = 310
        private const val BUTTON_WIDTH = 130
        private const val BUTTON_HEIGHT = HoplineUi.BUTTON_HEIGHT
        private const val BUTTON_GAP = 10
        private const val COLOR_NORMAL = HoplineScreen.TEXT
        private const val COLOR_ERROR = HoplineScreen.ERROR
    }
}
