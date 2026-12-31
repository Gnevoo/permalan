// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.show
import dev.permalan.client.ui.GboxesShareScreen
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gboxes.BoxedDriveBackend
import dev.permalan.cloud.gboxes.DriveFiles
import dev.permalan.cloud.gdrive.DriveAuthException
import dev.permalan.cloud.gdrive.DriveFailure
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.cloud.gdrive.DriveSignIn
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.config.CloudAccount
import dev.permalan.config.PermaLanStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * "gboxes" setup: the world's creator signs in with Google (normal sign-in, no picker) and the mod
 * prepares the world's storage in their Drive (a folder with the `dir` file, the box pool and the
 * link-shared `index`). Each friend then gets access with their own Google account by e-mail from
 * the share screen; invites carry no password or token.
 */
class GboxesSetupScreen(
    private val parentScreen: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    private val onConnected: ((CloudAccount) -> Unit)? = null,
) : StepWizardScreen(Component.translatable("permalan.gboxes.setup.title"), parentScreen) {

    @Volatile
    private var cancelled: Boolean = false
    private val signInLink = SignInLink()
    private var attemptId: Int = 0
    private var connected: Boolean = false
    private var connectedAccount: CloudAccount? = null

    override val steps: List<WizardStep> = listOf(
        WizardStep(
            titleKey = "permalan.gboxes.setup.title",
            bodyKey = "permalan.gboxes.setup.body",
            note = Component.translatable("permalan.gboxes.setup.note"),
        ),
    )

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        if (connected) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.gboxes.setup.share")) {
                    val acc = connectedAccount
                    if (acc != null) Minecraft.getInstance().show(GboxesShareScreen(this, acc))
                }.bounds(left, top, width, BUTTON_HEIGHT).build(),
            )
            var y = top + BUTTON_HEIGHT + 4
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.done")) {
                    // Opened for its account alone (settings, no world): go back instead of finishing a world.
                    if (onConnected != null || levelId.isBlank()) {
                        Minecraft.getInstance().show(parentScreen)
                    } else {
                        finish(levelId)
                    }
                }.bounds(left, y, width, BUTTON_HEIGHT).build(),
            )
            y += BUTTON_HEIGHT
            return y
        }
        val btn = Button.builder(Component.translatable("permalan.gboxes.setup.signin")) {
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
        return y
    }

    /** The world's display name for the Drive folder, falling back to the folder id when unavailable. */
    private fun worldName(): String {
        val serverName = Minecraft.getInstance().singleplayerServer?.worldData?.levelName
            ?.takeIf { it.isNotBlank() }
        if (serverName != null) return serverName
        return prettyWorldName(levelId).ifBlank { levelId }
    }

    private fun startSignIn() {
        val myAttempt = ++attemptId
        cancelled = false
        signInLink.clear()
        busy = true
        status = Component.translatable("permalan.gboxes.setup.waiting")
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()

        val name = worldName()
        Thread({
            var preparing = false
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
                if (cancelled) return@Thread
                preparing = true
                val files = DriveFiles(DriveTokenSource(refreshToken))
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    signInLink.clear()
                    status = Component.translatable(
                        "permalan.gboxes.setup.preparing", 0, BoxedDriveBackend.POOL_SIZE,
                    )
                    statusColor = HoplineScreen.TEXT
                    rebuildWidgets()
                }
                val indexId = BoxWorld.create(files, name, progress = { done, total ->
                    Minecraft.getInstance().execute {
                        if (attemptId != myAttempt) return@execute
                        status = Component.translatable("permalan.gboxes.setup.preparing", done, total)
                        statusColor = HoplineScreen.TEXT
                    }
                })
                val appKey = BoxWorld.creatorKey(indexId)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    signInLink.clear()
                    val acc = store.addAccount(
                        BoxWorld.PROVIDER,
                        appKey,
                        refreshToken,
                        "Google Drive (cada amigo con su cuenta)",
                    )
                    if (onConnected != null) onConnected.invoke(acc) else if (levelId.isNotBlank()) store.bind(levelId, acc.id)
                    connectedAccount = acc
                    connected = true
                    busy = false
                    status = Component.translatable("permalan.gboxes.setup.connected")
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
                    status = when {
                        failure == DriveFailure.SIGN_IN_AGAIN ->
                            Component.translatable("permalan.gboxes.setup.err_signin_again")
                        failure == DriveFailure.BROKER_DOWN ->
                            Component.translatable("permalan.gboxes.setup.err_broker_down")
                        failure == DriveFailure.RATE_LIMITED ->
                            Component.translatable("permalan.gboxes.setup.err_rate_limited")
                        preparing -> Component.translatable("permalan.gboxes.setup.err_prepare", code)
                        else -> Component.translatable("permalan.gboxes.setup.err_other", code)
                    }
                    statusColor = HoplineScreen.ERROR
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-GboxesSetup").apply { isDaemon = true }.start()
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
