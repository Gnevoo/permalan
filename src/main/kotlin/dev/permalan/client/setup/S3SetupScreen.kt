// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.openLink
import dev.hopline.compat.textFormatter
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.s3.S3Backend
import dev.permalan.cloud.s3.S3Config
import dev.permalan.config.PermaLanStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture

private const val R2_GUIDE_URL = "https://developers.cloudflare.com/r2/api/tokens/"

class S3SetupScreen(
    parent: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    private val onConnected: ((dev.permalan.config.CloudAccount) -> Unit)? = null,
) : StepWizardScreen(Component.translatable("permalan.setup.s3.title"), parent) {

    private var endpointText: String = ""
    private var regionText: String = "auto"
    private var bucketText: String = ""
    private var accessKeyText: String = ""
    private var secretAccessKeyText: String = ""
    private var prefixText: String = ""
    private var connected: Boolean = false
    private var testButton: Button? = null
    private var attemptId: Int = 0

    override val steps: List<WizardStep> = listOf(
        WizardStep(
            titleKey = "permalan.setup.s3.title",
            bodyKey = "permalan.setup.s3.intro",
        ),
    )

    private sealed interface Outcome {
        data class Ok(val cfg: S3Config) : Outcome
        object NoCas : Outcome
        data class Invalid(val message: String) : Outcome
        data class Failed(val message: String) : Outcome
    }

    private fun canSubmit(): Boolean =
        !busy && !connected &&
            endpointText.isNotBlank() &&
            bucketText.isNotBlank() &&
            accessKeyText.isNotBlank() &&
            secretAccessKeyText.isNotBlank()

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        val gap = 4
        val half = (width - 8) / 2
        val editable = !busy && !connected
        var y = top

        fun field(
            x: Int,
            w: Int,
            rowY: Int,
            labelKey: String,
            value: String,
            onChanged: (String) -> Unit,
        ): EditBox {
            val box = EditBox(font, x, rowY, w, BUTTON_HEIGHT, Component.translatable(labelKey))
            box.setMaxLength(512)
            box.setHint(Component.translatable(labelKey))
            box.value = value
            box.setEditable(editable)
            box.setResponder { text ->
                onChanged(text)
                testButton?.active = canSubmit()
            }
            addRenderableWidget(box)
            return box
        }

        field(left, width, y, "permalan.setup.s3.endpoint", endpointText) { endpointText = it }
        y += BUTTON_HEIGHT + gap

        field(left, half, y, "permalan.setup.s3.bucket", bucketText) { bucketText = it }
        field(left + half + 8, width - half - 8, y, "permalan.setup.s3.region", regionText) { regionText = it }
        y += BUTTON_HEIGHT + gap

        field(left, width, y, "permalan.setup.s3.access_key_id", accessKeyText) { accessKeyText = it }
        y += BUTTON_HEIGHT + gap

        val secretBox = field(left, width, y, "permalan.setup.s3.secret_access_key", secretAccessKeyText) {
            secretAccessKeyText = it
        }
        secretBox.textFormatter { visible, _ ->
            FormattedCharSequence.forward("*".repeat(visible.length), Style.EMPTY)
        }
        y += BUTTON_HEIGHT + gap

        field(left, width, y, "permalan.setup.s3.prefix", prefixText) { prefixText = it }
        y += BUTTON_HEIGHT + 6

        val gapX = 6
        val actionW = (width - gapX) / 2
        if (connected) {
            testButton = null
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.done")) {
                    finish(levelId)
                }.bounds(left, y, actionW, BUTTON_HEIGHT).build()
            )
        } else {
            val testBtn = Button.builder(Component.translatable("permalan.setup.s3.test_and_save")) {
                startTest()
            }.bounds(left, y, actionW, BUTTON_HEIGHT).build()
            testBtn.active = canSubmit()
            testButton = testBtn
            addRenderableWidget(testBtn)
        }
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.setup.s3.open_guide")) {
                openLink(R2_GUIDE_URL)
            }.bounds(left + actionW + gapX, y, width - actionW - gapX, BUTTON_HEIGHT).build()
        )

        return y + BUTTON_HEIGHT
    }

    private fun startTest() {
        val myAttempt = ++attemptId
        busy = true
        status = Component.translatable("permalan.setup.s3.testing")
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()

        val endpoint = endpointText
        val region = regionText
        val bucket = bucketText
        val accessKey = accessKeyText
        val secretKey = secretAccessKeyText
        val prefix = prefixText

        CompletableFuture.supplyAsync {
            runTest(endpoint, region, bucket, accessKey, secretKey, prefix)
        }.whenComplete { outcome, error ->
            Minecraft.getInstance().execute {
                if (attemptId != myAttempt) return@execute
                busy = false
                when (outcome) {
                    null -> {
                        val detail = error?.let { "${it.javaClass.simpleName}: ${it.message ?: ""}".trim() } ?: "unknown"
                        PermaLan.LOG.warn("S3 setup check failed: {}", error?.javaClass?.simpleName ?: "unknown")
                        status = Component.translatable("permalan.setup.s3.error", detail)
                        statusColor = HoplineScreen.ERROR
                    }
                    is Outcome.Invalid -> {
                        status = Component.translatable("permalan.setup.s3.error", outcome.message)
                        statusColor = HoplineScreen.ERROR
                    }
                    is Outcome.Failed -> {
                        status = Component.translatable("permalan.setup.s3.error", outcome.message)
                        statusColor = HoplineScreen.ERROR
                    }
                    is Outcome.NoCas -> {
                        status = Component.translatable("permalan.setup.s3.no_cas")
                        statusColor = HoplineScreen.ERROR
                    }
                    is Outcome.Ok -> {
                        try {
                            val acc = store.addAccount(
                                "s3",
                                outcome.cfg.appKey(),
                                outcome.cfg.credential(),
                                "S3 (${outcome.cfg.bucket})",
                            )
                            if (onConnected != null) onConnected.invoke(acc) else store.bind(levelId, acc.id)
                            connected = true
                            status = Component.translatable("permalan.setup.s3.ok")
                            statusColor = HoplineUi.SUCCESS
                        } catch (e: Exception) {
                            PermaLan.LOG.warn("S3 setup save failed: {}", e.javaClass.simpleName)
                            status = Component.translatable(
                                "permalan.setup.s3.error",
                                "${e.javaClass.simpleName}: ${e.message ?: ""}".trim(),
                            )
                            statusColor = HoplineScreen.ERROR
                        }
                    }
                }
                rebuildWidgets()
            }
        }
    }

    private fun runTest(
        endpointInput: String,
        regionInput: String,
        bucketInput: String,
        accessKey: String,
        secretKey: String,
        prefixInput: String,
    ): Outcome {
        val cfg = try {
            val rawEndpoint = endpointInput.trim()
            val endpoint: String
            val region: String
            if (rawEndpoint.contains("://")) {
                endpoint = rawEndpoint.trimEnd('/')
                region = regionInput.trim().ifEmpty { "auto" }
            } else {
                endpoint = S3Config.r2Endpoint(rawEndpoint)
                region = "auto"
            }
            var prefix = prefixInput.trim().trimStart('/')
            if (prefix.isNotEmpty() && !prefix.endsWith("/")) prefix += "/"
            S3Config(
                endpoint = endpoint,
                region = region,
                bucket = bucketInput.trim(),
                prefix = prefix,
                accessKeyId = accessKey.trim(),
                secretAccessKey = secretKey.trim(),
            )
        } catch (e: IllegalArgumentException) {
            return Outcome.Invalid(e.message ?: e.javaClass.simpleName)
        }

        val key = "permalan-setup-check/" + UUID.randomUUID()
        val okBytes = "ok".toByteArray(Charsets.UTF_8)
        return try {
            val backend = S3Backend(cfg)
            val first = backend.writeIfMatch(key, okBytes, null)
            if (first !is CasResult.Ok) {
                throw IOException("The initial conditional write was not accepted")
            }
            val second = backend.writeIfMatch(key, "again".toByteArray(Charsets.UTF_8), null)
            if (second is CasResult.Ok) {
                runCatching { backend.delete(key) }
                Outcome.NoCas
            } else {
                val read = backend.readSmall(key)
                if (read == null || !read.bytes.contentEquals(okBytes)) {
                    throw IOException("Read-back did not return the written content")
                }
                backend.delete(key)
                Outcome.Ok(cfg)
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("S3 setup check failed: {}: {}", e.javaClass.simpleName, e.message)
            Outcome.Failed("${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        }
    }

    override fun onCancelBusy() {
        attemptId++
        busy = false
        status = Component.translatable("permalan.setup.error.cancelled")
        statusColor = HoplineScreen.ERROR
        rebuildWidgets()
    }

    override fun removed() {
        if (busy) {
            attemptId++
            busy = false
        }
        super.removed()
    }
}
