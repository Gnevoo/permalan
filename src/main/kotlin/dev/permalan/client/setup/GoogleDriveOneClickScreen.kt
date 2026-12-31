// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.permalan.cloud.gdrive.DriveAuthException
import dev.permalan.cloud.gdrive.DriveBackend
import dev.permalan.cloud.gdrive.DriveFailure
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.cloud.gdrive.DriveSignIn
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.hopline.compat.show
import dev.permalan.config.CloudAccount
import dev.permalan.config.PermaLanStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * One-click Google Drive setup: the browser signs in through PermaLAN's broker and the mod stores
 * the refresh token and the id of the "PermaLAN" folder in the player's Drive (scope drive.file).
 */
class GoogleDriveOneClickScreen(
    private val parentScreen: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    private val onConnected: ((CloudAccount) -> Unit)? = null,
) : StepWizardScreen(Component.translatable("permalan.setup.gdrive1.title"), parentScreen) {

    @Volatile
    private var cancelled: Boolean = false
    private val signInLink = SignInLink()
    private var attemptId: Int = 0
    private var connected: Boolean = false
    private var brokerDown: Boolean = false

    override val steps: List<WizardStep> = listOf(
        WizardStep(
            titleKey = "permalan.setup.gdrive1.title",
            bodyKey = "permalan.setup.gdrive1.body",
            note = Component.translatable("permalan.setup.gdrive1.note"),
        ),
    )

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        if (connected) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.done")) {
                    // Opened for its account alone (settings, no world): go back instead of finishing a world.
                    if (onConnected != null || levelId.isBlank()) {
                        Minecraft.getInstance().show(parentScreen)
                    } else {
                        finish(levelId)
                    }
                }.bounds(left, top, width, BUTTON_HEIGHT).build(),
            )
            return top + BUTTON_HEIGHT
        }
        val btn = Button.builder(Component.translatable("permalan.setup.gdrive1.signin")) {
            startSignIn()
        }.bounds(left, top, width, BUTTON_HEIGHT).build()
        btn.active = !busy
        addRenderableWidget(btn)
        var y = top + BUTTON_HEIGHT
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
        if (brokerDown) {
            y += 6
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.gdrive1.advanced")) {
                    Minecraft.getInstance().show(GoogleSetupScreen(parentScreen, levelId, store, onConnected))
                }.bounds(left, y, width, BUTTON_HEIGHT).build(),
            )
            y += BUTTON_HEIGHT
        }
        return y
    }

    private fun startSignIn() {
        val myAttempt = ++attemptId
        cancelled = false
        signInLink.clear()
        brokerDown = false
        busy = true
        status = Component.translatable("permalan.setup.gdrive1.waiting")
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()

        Thread({
            try {
                val tokens = DriveSignIn(
                    openBrowser = { url ->
                        signInLink.open(url)
                        Minecraft.getInstance().execute {
                            if (attemptId == myAttempt) rebuildWidgets()
                        }
                    },
                    spanish = net.minecraft.client.Minecraft.getInstance().options.languageCode.lowercase(java.util.Locale.ROOT).startsWith("es"),
                ).run(isCancelled = { cancelled })
                val refreshToken = tokens.refreshToken
                    ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
                val backend = DriveBackend("", DriveTokenSource(refreshToken))
                val root = backend.rootId()
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    signInLink.clear()
                    val acc = store.addAccount("gdrive", root, refreshToken, "Google Drive")
                    if (onConnected != null) onConnected.invoke(acc) else if (levelId.isNotBlank()) store.bind(levelId, acc.id)
                    connected = true
                    busy = false
                    status = Component.translatable("permalan.setup.gdrive1.connected")
                    statusColor = HoplineUi.SUCCESS
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                val failure = DriveProblems.failureOf(e)
                val code = (e as? DriveAuthException)?.code ?: e.javaClass.simpleName
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    signInLink.clear()
                    busy = false
                    brokerDown = failure == DriveFailure.BROKER_DOWN
                    status = when (failure) {
                        DriveFailure.SIGN_IN_AGAIN ->
                            Component.translatable("permalan.setup.gdrive1.err_signin_again")
                        DriveFailure.BROKER_DOWN ->
                            Component.translatable("permalan.setup.gdrive1.err_broker_down")
                        DriveFailure.RATE_LIMITED ->
                            Component.translatable("permalan.setup.gdrive1.err_rate_limited")
                        else -> Component.translatable("permalan.setup.gdrive1.err_other", code)
                    }
                    statusColor = HoplineScreen.ERROR
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-GoogleDriveSignIn").apply { isDaemon = true }.start()
    }

    override fun onCancelBusy() {
        cancelled = true
        signInLink.clear()
        attemptId++
        busy = false
        status = Component.translatable("permalan.setup.error.cancelled")
        statusColor = HoplineScreen.ERROR
        rebuildWidgets()
    }

    override fun removed() {
        if (busy) {
            cancelled = true
            signInLink.clear()
            attemptId++
            busy = false
        }
        super.removed()
    }
}
