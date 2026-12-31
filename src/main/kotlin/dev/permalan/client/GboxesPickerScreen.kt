// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.compat.show
import dev.permalan.PermaLan
import dev.permalan.cloud.gboxes.BoxIndex
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.cloud.gboxes.DriveFiles
import dev.permalan.cloud.gdrive.DriveAuthException
import dev.permalan.cloud.gdrive.DriveFailure
import dev.permalan.cloud.gdrive.DriveProblems
import dev.permalan.cloud.gdrive.DriveSignIn
import dev.permalan.cloud.gdrive.DriveTokenSource
import dev.permalan.client.setup.SignInLink
import dev.permalan.client.setup.StepWizardScreen
import dev.permalan.client.setup.WizardStep
import dev.permalan.config.CloudAccount
import dev.permalan.invite.Invite
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * One-time Google Picker sign-in for a friend joining a `gboxes` world with their OWN account.
 *
 * The world's file ids come from the share's anonymous index; [DriveSignIn] runs the picker flow in
 * the browser; then every id is checked for read access. With all ids granted, the player's own
 * account is stored and [onReady] restarts the join that opened this screen. Missing ids mean the
 * creator has not shared the world with the player's Google e-mail yet (or they pressed Insert
 * without selecting the files with Ctrl+A first).
 */
class GboxesPickerScreen(
    parent: Screen?,
    private val invite: Invite,
    private val onReady: (CloudAccount) -> Unit,
) : StepWizardScreen(Component.translatable("permalan.gboxes.join.title"), parent) {

    @Volatile
    private var cancelled: Boolean = false
    private val signInLink = SignInLink()
    /** Files still missing after the last Picker round; the next round offers only these. */
    @Volatile private var pendingIds: List<String>? = null
    private var attemptId: Int = 0

    override val steps: List<WizardStep> = listOf(
        WizardStep(
            titleKey = "permalan.gboxes.join.title",
            bodyKey = "permalan.gboxes.join.body",
            note = Component.translatable("permalan.gboxes.join.note"),
        ),
    )

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        val btn = Button.builder(Component.translatable("permalan.gboxes.join.open")) {
            startPicker()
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

    private fun startPicker() {
        val myAttempt = ++attemptId
        cancelled = false
        signInLink.clear()
        busy = true
        status = Component.translatable("permalan.gboxes.join.waiting")
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()

        Thread({
            try {
                val index = try {
                    BoxIndex.fetchPublic(BoxWorld.indexIdOf(invite.appKey))
                } catch (e: Exception) {
                    PermaLan.LOG.warn(
                        "GBoxes join: could not read the world index: {}", e.javaClass.simpleName,
                    )
                    showStatus(
                        myAttempt,
                        Component.translatable("permalan.gboxes.join.err_index"),
                        HoplineScreen.ERROR,
                    )
                    return@Thread
                }
                val ids = index.allIds()
                // The Google Picker selects at most 100 files at a time: a retry offers only the files
                // still missing, so each round is one Ctrl+A.
                val offer = (pendingIds?.takeIf { it.isNotEmpty() } ?: ids).take(MAX_PICK)
                val tokens = DriveSignIn(
                    openBrowser = { url ->
                        signInLink.open(url)
                        Minecraft.getInstance().execute {
                            if (attemptId == myAttempt) rebuildWidgets()
                        }
                    },
                    spanish = net.minecraft.client.Minecraft.getInstance().options.languageCode.lowercase(java.util.Locale.ROOT).startsWith("es"),
                ).run(timeoutMs = PICK_TIMEOUT_MS, pickerFileIds = offer, isCancelled = { cancelled })
                val refreshToken = tokens.refreshToken
                    ?: throw DriveAuthException(DriveFailure.OTHER, "bad_response")
                val files = DriveFiles(DriveTokenSource(refreshToken))
                val missingIds = missingIds(ids, files)
                pendingIds = missingIds
                val missing = missingIds.size
                val email = if (missing == ids.size) files.userEmail() else null
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    signInLink.clear()
                    if (missing == 0) {
                        val acc = PermaLanClient.store.addAccount(
                            BoxWorld.PROVIDER,
                            invite.appKey,
                            refreshToken,
                            ACCOUNT_LABEL,
                        )
                        PermaLanClient.store.rememberGuestWorld(invite.cloudId, acc.id)
                        onReady.invoke(acc)
                        return@execute
                    }
                    busy = false
                    if (missing == ids.size) {
                        status = Component.translatable("permalan.gboxes.join.err_not_shared", email ?: "?")
                    } else {
                        status = Component.translatable("permalan.gboxes.join.err_missing", missing, ids.size)
                    }
                    statusColor = HoplineScreen.ERROR
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn(
                    "GBoxes join: Google sign-in failed: {}",
                    (e as? DriveAuthException)?.code ?: e.javaClass.simpleName,
                )
                val failure = DriveProblems.failureOf(e)
                val message = when (failure) {
                    DriveFailure.SIGN_IN_AGAIN -> Component.translatable("permalan.gboxes.join.err_signin_again")
                    DriveFailure.BROKER_DOWN -> Component.translatable("permalan.gboxes.join.err_broker_down")
                    DriveFailure.RATE_LIMITED -> Component.translatable("permalan.gboxes.join.err_rate_limited")
                    else -> Component.translatable(
                        "permalan.gboxes.join.err_other",
                        (e as? DriveAuthException)?.code ?: e.javaClass.simpleName,
                    )
                }
                showStatus(myAttempt, message, HoplineScreen.ERROR)
            }
        }, "PermaLAN-GBoxesPicker").apply { isDaemon = true }.start()
    }

    /** Shows a final status on the client thread; the Open Google button stays available for a retry. */
    private fun showStatus(myAttempt: Int, message: Component, color: Int) {
        Minecraft.getInstance().execute {
            if (attemptId != myAttempt) return@execute
            signInLink.clear()
            busy = false
            status = message
            statusColor = color
            rebuildWidgets()
        }
    }

    /** The [ids] the signed-in account cannot read yet, checked [CHECK_THREADS] at a time. */
    private fun missingIds(ids: List<String>, files: DriveFiles): List<String> {
        val pool = Executors.newFixedThreadPool(CHECK_THREADS) { runnable ->
            Thread(runnable, "PermaLAN-GBoxes-Check").apply { isDaemon = true }
        }
        try {
            val checks = ids.map { id -> id to pool.submit(Callable { files.meta(id) == null }) }
            return checks.filter { (_, check) -> check.get() }.map { it.first }
        } finally {
            pool.shutdownNow()
        }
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

    private companion object {
        const val CHECK_THREADS = 8
        /** Most files the Google Picker lets a user select at once (Google rejects more than 100). */
        const val MAX_PICK = 100
        /** Selecting ~100 files by hand takes a while: wait longer than the normal 5-minute sign-in. */
        const val PICK_TIMEOUT_MS = 20 * 60_000L

        /** Label for the player's own gboxes account (one per world, one per friend). */
        const val ACCOUNT_LABEL = "Google Drive (cada amigo con su cuenta)"
    }
}
