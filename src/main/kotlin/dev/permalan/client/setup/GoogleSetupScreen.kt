// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.setup

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.compat.openLink
import dev.hopline.compat.show
import com.google.gson.JsonParser
import dev.permalan.cloud.gscript.GoogleScriptBackend
import dev.permalan.config.PermaLanStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale

private const val GIB_BYTES = 1024.0 * 1024.0 * 1024.0
// New project, with Google's UI in the same language as the screenshots the wizard shows.
private const val APPS_SCRIPT_NEW_URL = "https://script.google.com/home/projects/create?hl="
private const val BRIDGE_RESOURCE = "/assets/permalan/gdrive-bridge/Code.gs"
private const val MANIFEST_RESOURCE = "/assets/permalan/gdrive-bridge/appsscript.json"
private const val MIN_BRIDGE_VERSION = 3
private val GSCRIPT_URL_REGEX = Regex("^https://script\\.google\\.com/macros/s/[A-Za-z0-9_-]+/exec$")

class GoogleSetupScreen(
    parent: Screen?,
    private val levelId: String,
    private val store: PermaLanStore,
    private val onConnected: ((dev.permalan.config.CloudAccount) -> Unit)? = null,
) : StepWizardScreen(Component.translatable("permalan.setup.gscript.title"), parent) {

    private var urlText: String = store.ownAccounts()
        .filter { it.provider == "gscript" }
        .maxByOrNull { it.createdAt }
        ?.appKey
        ?: ""
    private var connected: Boolean = false
    private var attemptId: Int = 0
    private var connectButton: Button? = null

    private fun page(
        n: Int,
        actions: List<Pair<String, () -> Unit>> = emptyList(),
        images: List<WizardImage> = emptyList(),
    ): WizardStep = WizardStep(
        titleKey = "permalan.setup.g2.p$n.title",
        bodyKey = "permalan.setup.g2.p$n.body",
        actions = actions,
        images = images,
    )

    override val steps: List<WizardStep> = listOf(
        page(
            1,
            actions = listOf(
                "permalan.setup.gscript.open" to {
                    openLink(APPS_SCRIPT_NEW_URL + if (spanishShots) "es" else "en")
                }
            ),
        ),
        page(
            2,
            actions = listOf(
                "permalan.setup.gscript.copy" to {
                    copyResource(BRIDGE_RESOURCE, "Missing bridge script", "permalan.setup.gscript.copied")
                }
            ),
            images = listOf(googleImage("02_guardar", 470, 142)),
        ),
        page(3, images = listOf(googleImage("03_ajustes", 640, 297))),
        page(
            4,
            actions = listOf(
                "permalan.setup.g2.copy_manifest" to {
                    copyResource(MANIFEST_RESOURCE, "Missing appsscript.json", "permalan.setup.gscript.copied_manifest")
                }
            ),
            images = listOf(googleImage("04_manifiesto", 640, 357)),
        ),
        page(5, images = listOf(googleImage("05_ejecutar", 600, 272))),
        page(6, images = listOf(googleImage("06_revisar_permisos", 600, 234))),
        page(7, images = listOf(googleImage("07_no_verificada", 640, 648))),
        page(8, images = listOf(googleImage("08_acceso", 640, 690))),
        page(9, images = listOf(googleImage("09_continuar", 640, 698))),
        page(10, images = listOf(googleImage("10_registro", 560, 118))),
        page(11, images = listOf(googleImage("11_implementar", 280, 264))),
        page(12, images = listOf(googleImage("12_nueva_implementacion", 640, 506))),
        page(13, images = listOf(googleImage("13_url", 640, 506))),
        page(14),
    )

    /** Screenshots of Google in Spanish for a Spanish game, in English otherwise. */
    // A getter, not a stored value: `steps` (declared above) calls googleImage while this class is
    // still being initialised, when a stored property here would still be false.
    private val spanishShots: Boolean
        get() = net.minecraft.client.Minecraft.getInstance().options.languageCode.lowercase(java.util.Locale.ROOT).startsWith("es")

    private fun googleImage(name: String, width: Int, height: Int): WizardImage {
        val es = if (spanishShots) SPANISH_SIZES[name] else null
        return WizardImage(
            texture = dev.hopline.compat.resourceId(
                "permalan",
                if (es != null) "textures/gui/google/es/$name.png" else "textures/gui/google/$name.png",
            ),
            width = es?.first ?: width,
            height = es?.second ?: height,
            captionKey = "permalan.wizardimg.$name",
        )
    }

    private companion object {
        /** Pixel sizes of the Spanish screenshots (textures/gui/google/es). */
        val SPANISH_SIZES: Map<String, Pair<Int, Int>> = mapOf(
        "02_guardar" to (460 to 112),
        "03_ajustes" to (640 to 309),
        "04_manifiesto" to (640 to 353),
        "05_ejecutar" to (640 to 221),
        "06_revisar_permisos" to (580 to 237),
        "07_no_verificada" to (619 to 700),
        "08_acceso" to (640 to 376),
        "09_continuar" to (498 to 700),
        "10_registro" to (640 to 129),
        "11_implementar" to (400 to 212),
        "12_nueva_implementacion" to (640 to 505),
        "13_url" to (640 to 505)
        )
    }

    override fun buildFinalStep(top: Int, left: Int, width: Int): Int {
        val urlBox = EditBox(
            font,
            left,
            top,
            width,
            BUTTON_HEIGHT,
            Component.translatable("permalan.setup.gscript.url"),
        )
        urlBox.setMaxLength(300)
        urlBox.setHint(Component.translatable("permalan.setup.gscript.url"))
        urlBox.value = urlText
        urlBox.setEditable(!busy && !connected)
        urlBox.setResponder { text ->
            urlText = text
            connectButton?.active = !busy && !connected && text.isNotBlank()
        }
        addRenderableWidget(urlBox)

        val btnY = top + BUTTON_HEIGHT + 6
        if (connected) {
            connectButton = null
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.setup.done")) {
                    // Opened for its account alone (settings, no world): go back instead of finishing a world.
                    if (onConnected != null || levelId.isBlank()) {
                        Minecraft.getInstance().show(parent)
                    } else {
                        finish(levelId)
                    }
                }.bounds(left, btnY, width, BUTTON_HEIGHT).build()
            )
        } else {
            val connectBtn = Button.builder(Component.translatable("permalan.setup.dropbox.connect")) {
                startConnect()
            }.bounds(left, btnY, width, BUTTON_HEIGHT).build()
            connectBtn.active = !busy && urlText.isNotBlank()
            connectButton = connectBtn
            addRenderableWidget(connectBtn)
        }

        return btnY + BUTTON_HEIGHT
    }

    private fun copyResource(resourcePath: String, missingMessage: String, copiedKey: String) {
        val text = GoogleSetupScreen::class.java.getResourceAsStream(resourcePath)?.use { input ->
            input.readBytes().toString(StandardCharsets.UTF_8)
        }
        if (text == null) {
            status = Component.translatable("permalan.setup.error.generic", missingMessage)
            statusColor = HoplineScreen.ERROR
            return
        }
        Minecraft.getInstance().keyboardHandler.clipboard = text
        status = Component.translatable(copiedKey)
        statusColor = HoplineScreen.TEXT
    }

    /** Maps a failed connection attempt to an actionable message instead of the raw error text. */
    private fun mapConnectFailure(msg: String): Component {
        val lower = msg.lowercase(Locale.ROOT)
        return when {
            lower.contains("script function not found") ->
                Component.translatable("permalan.setup.gscript.script_missing")
            lower.contains("non-json") || lower.contains("authorization is required") ->
                Component.translatable("permalan.setup.gscript.not_authorized")
            lower.contains("has not been used in project") || lower.contains("accessnotconfigured") ||
                lower.contains("service_disabled") || lower.contains("drive api") ||
                lower.contains("api de google drive") ->
                Component.translatable("permalan.setup.gscript.drive_api_disabled")
            else -> Component.translatable("permalan.setup.error.generic", msg)
        }
    }

    private fun startConnect() {
        val url = urlText.trim()
        if (!GSCRIPT_URL_REGEX.matches(url)) {
            status = Component.translatable("permalan.setup.gscript.bad_url")
            statusColor = HoplineScreen.ERROR
            return
        }

        val myAttempt = ++attemptId
        busy = true
        status = Component.translatable("permalan.setup.gscript.testing")
        statusColor = HoplineScreen.TEXT
        rebuildWidgets()

        Thread({
            try {
                val probe = GoogleScriptBackend(url)
                val quota = probe.quota()
                // A real Drive call through the bridge: fails (and is mapped to a clear message by
                // mapConnectFailure) when the script is not authorized or the Drive API is disabled.
                // quota() alone is not enough: it reports -1 on purpose when the reduced scope hides it.
                probe.readSmall("permalan-check/none.json")
                val version = fetchBridgeVersion(url)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    busy = false
                    val acc = store.addAccount("gscript", url, "", "Google Drive")
                    if (onConnected != null) onConnected.invoke(acc) else if (levelId.isNotBlank()) store.bind(levelId, acc.id)
                    connected = true
                    warning = if (version != null && version < MIN_BRIDGE_VERSION) {
                        Component.translatable("permalan.setup.google.old_bridge")
                    } else {
                        null
                    }
                    val freeGib = String.format(Locale.ROOT, "%.1f", quota.freeBytes / GIB_BYTES)
                    status = Component.translatable("permalan.setup.dropbox.connected", freeGib)
                    statusColor = HoplineUi.SUCCESS
                    rebuildWidgets()
                }
            } catch (e: Exception) {
                val failure = mapConnectFailure(e.message ?: e.javaClass.simpleName)
                Minecraft.getInstance().execute {
                    if (attemptId != myAttempt) return@execute
                    busy = false
                    status = failure
                    statusColor = HoplineScreen.ERROR
                    rebuildWidgets()
                }
            }
        }, "PermaLAN-GoogleConnect").apply { isDaemon = true }.start()
    }

    /** Calls the bridge's doGet (GET on /exec, following redirects) and returns its `version`, or null if unknown. */
    private fun fetchBridgeVersion(url: String): Int? {
        return try {
            val client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20))
                .build()
            val request = HttpRequest.newBuilder(URI(url))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (response.statusCode() !in 200..299) return null
            val parsed = JsonParser.parseString(response.body())
            if (!parsed.isJsonObject) return null
            val version = parsed.asJsonObject.get("version")
            if (version == null || !version.isJsonPrimitive || !version.asJsonPrimitive.isNumber) 1
            else version.asInt
        } catch (e: Exception) {
            null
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
