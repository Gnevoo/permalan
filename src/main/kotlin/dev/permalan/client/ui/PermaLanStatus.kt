// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.HookRegistration
import dev.hopline.client.settings.SettingsPage
import dev.hopline.client.settings.SettingsPages
import dev.hopline.client.status.HostStatusSource
import dev.hopline.client.status.HostStatusSources
import dev.hopline.client.status.StatusButton
import dev.hopline.client.status.StatusColumn
import dev.hopline.client.status.StatusPlayer
import dev.hopline.client.status.StatusSectionProvider
import dev.hopline.client.status.StatusSections
import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.InfoColumns
import dev.hopline.compat.copiedText
import dev.hopline.compat.show
import dev.hopline.p2p.P2pDiagnostics
import dev.permalan.client.ClientSettings
import dev.permalan.client.HostController
import dev.permalan.client.StatusSnapshot
import dev.permalan.handoff.CopyStage
import dev.permalan.handoff.HandoffOverview
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * PermaLAN's part of Hopline's world status screen ([dev.hopline.client.status.HoplineStatus]): a
 * host status source (active world, open routes, players) and two sections, the world (name, host,
 * cloud, backups, free space, last errors) with its buttons, and the P2P state. Registered once at
 * client init; the hook registrations live for the lifetime of the game and are never closed.
 */
internal object PermaLanStatus {
    private val registrations = ArrayList<HookRegistration>()
    private var registered = false

    private sealed class FreeSpaceState {
        data object Loading : FreeSpaceState()
        data class Loaded(val freeBytes: Long?, val totalBytes: Long?) : FreeSpaceState()
    }

    @Volatile
    private var freeSpaceState: FreeSpaceState = FreeSpaceState.Loading
    private var freeSpaceRequested: Boolean = false

    // The invite is read from the store files on disk, so it is only recomputed when the
    // hosting session changes, not on every button refresh. The copy button still reads it fresh.
    private var inviteKey: Triple<Boolean, String?, String?>? = null
    private var inviteAvailable: Boolean = false
    private var copiedUntilMs: Long = 0L

    fun register() {
        if (registered) return
        registered = true
        registrations.add(HostStatusSources.register(hostSource))
        registrations.add(StatusSections.register(worldSection))
        registrations.add(SettingsPages.register(settingsPage))
    }

    private val settingsPage = object : SettingsPage {
        override val id: String = "permalan"
        override val order: Int = 100
        override fun title(): Component = Component.translatable("permalan.settings.page.title")
        override fun description(): Component = Component.translatable("permalan.settings.page.desc")
        override fun open(parent: Screen): Screen = PermaLanSettingsScreen(parent)
    }

    private val hostSource = object : HostStatusSource {
        override fun isActive(): Boolean = HostController.statusSnapshot().hosting

        override fun routes(): List<String> {
            val snap = HostController.statusSnapshot()
            return snap.transports
                .map { it.type.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { formatTransportType(it) }
                .distinct()
        }

        override fun players(): List<StatusPlayer> =
            HostController.statusSnapshot().players.map { StatusPlayer(it.name, it.via, it.rttMs) }
    }

    private val worldSection = object : StatusSectionProvider {
        override val id: String = "permalan:world"
        override val order: Int = 50
        override val column: StatusColumn = StatusColumn.LEFT

        override fun title(): Component = Component.translatable("permalan.status.section.world")

        // Shown while PermaLAN hosts, or when no mod shares the world at all; hidden when
        // Hopline shares a plain world.
        override fun visible(): Boolean =
            HostController.statusSnapshot().hosting || HostStatusSources.active() == null

        override fun draw(cols: InfoColumns) {
            drawWorldSection(cols, HostController.statusSnapshot())
        }

        override fun buttons(): List<StatusButton> {
            val hosting = HostController.statusSnapshot().hosting
            val result = ArrayList<StatusButton>(4)
            // Worlds on "each friend's own Google account": the creator adds or removes friends by e-mail here.
            gboxesCreatorAccount()?.let { account ->
                result.add(StatusButton(label = { Component.translatable("permalan.status.gboxes_share") }) { parent ->
                    Minecraft.getInstance().show(GboxesShareScreen(parent, account))
                })
            }
            result.add(
                StatusButton(label = { Component.translatable("permalan.settings.open") }) { parent ->
                    val ctx = HostController.settingsContext()
                    Minecraft.getInstance().show(
                        WorldSettingsScreen(
                            parent,
                            ctx.backend,
                            ctx.cloudId,
                            ctx.server,
                            ctx.server != null && ctx.cloudId != null,
                        )
                    )
                },
            )
            if (HandoffOverview.current != null) {
                result.add(
                    StatusButton(label = { Component.translatable("permalan.next_host.button") }) { parent ->
                        if (HostController.statusSnapshot().hosting) {
                            val ctx = HostController.settingsContext()
                            Minecraft.getInstance().show(
                                NextHostScreen(
                                    parent,
                                    ctx.backend,
                                    ctx.cloudId,
                                    ctx.server,
                                    ctx.server != null && ctx.cloudId != null && ctx.backend != null,
                                    HostController.fastHandoff,
                                    HostController.priorityHosts,
                                )
                            )
                        } else {
                            val overview = HandoffOverview.current ?: return@StatusButton
                            Minecraft.getInstance().show(
                                NextHostScreen(
                                    parent,
                                    null,
                                    null,
                                    null,
                                    false,
                                    overview.stage != CopyStage.OFF,
                                    overview.preferred,
                                )
                            )
                        }
                    },
                )
            }
            result.add(
                StatusButton(label = { Component.translatable("permalan.backups.open_short") }) { parent ->
                    dev.permalan.client.Backups.open(parent)
                },
            )
            if (!hosting) return result
            result.add(
                StatusButton(
                    label = { copyButtonLabel() },
                    active = { copyInviteActive() },
                ) {
                    val invite = extractCopyValue(HostController.inviteChatLine())
                    if (invite != null) {
                        Minecraft.getInstance().keyboardHandler.clipboard = invite
                        copiedUntilMs = System.currentTimeMillis() + COPIED_FEEDBACK_MS
                    }
                },
            )
            // Debug mode lives on the PermaLAN settings page (B47): one less button row here.
            return result
        }
    }

    private fun drawNextHost(cols: InfoColumns, o: HandoffOverview) {
        val text = Component.translatable(
            "permalan.next_host.short." + o.stage.name.lowercase(Locale.ROOT),
            o.next ?: "",
            o.amount,
        ).string
        val color = when (o.stage) {
            CopyStage.READY, CopyStage.SLOW -> COLOR_GOOD
            CopyStage.OFF, CopyStage.NOBODY -> COLOR_GRAY
            else -> COLOR_WARN
        }
        cols.item("permalan.status.label.next_host", text, color)
    }

    private fun drawWorldSection(cols: InfoColumns, snap: StatusSnapshot) {
        if (!snap.hosting) {
            // No hosting session: nothing to report, and the next one asks for the free space again.
            freeSpaceRequested = false
            freeSpaceState = FreeSpaceState.Loading
            val overview = HandoffOverview.current
            if (overview != null) {
                cols.item("permalan.status.label.host", overview.host)
                drawNextHost(cols, overview)
                return
            }
            // Right after opening a PermaLAN world the session is still starting (lease, settings):
            // say so instead of "not hosted", which read as wrong until the first status arrived (B44).
            val key = if (HostController.isHosting()) "permalan.status.starting" else "permalan.status.not_hosting"
            cols.plainLine(Component.translatable(key).string, COLOR_DIM)
            return
        }
        if (!freeSpaceRequested) {
            freeSpaceRequested = true
            freeSpaceState = FreeSpaceState.Loading
            HostController.fetchFreeSpace { freeBytes, totalBytes ->
                freeSpaceState = FreeSpaceState.Loaded(freeBytes, totalBytes)
            }
        }

        cols.item("permalan.status.label.world", snap.worldName ?: "-")
        cols.item("permalan.status.label.host", snap.holderName ?: "-")
        HandoffOverview.current?.let { drawNextHost(cols, it) }
        cols.item("permalan.status.label.cloud", formatProvider(snap.provider))
        val hasSync = snap.lastSyncMillis != null
        cols.item(
            "permalan.status.label.last_copy",
            formatLastSync(snap).string,
            if (hasSync) COLOR_VALUE else COLOR_WARN,
        )
        cols.item("permalan.status.label.next_copy", formatNextSync(snap).string)
        val (freeText, freeColor) = when (val st = freeSpaceState) {
            FreeSpaceState.Loading -> Component.translatable("permalan.status.free_space_loading").string to COLOR_GRAY
            is FreeSpaceState.Loaded -> formatFreeSpace(st).string to if (st.freeBytes != null) COLOR_VALUE else COLOR_WARN
        }
        cols.item("permalan.status.label.free_space", freeText, freeColor)
        // P2P state and notifications here, not in a second "direct connection" section beside
        // Hopline's own (B47).
        drawP2pSection(cols, snap)
        snap.lastError?.let { cols.item("permalan.status.error", it, COLOR_BAD) }
        dev.permalan.client.ExitSync.lastExitError?.let {
            cols.plainLine(Component.translatable("permalan.status.exit_error", it).string, COLOR_BAD)
        }
    }

    private fun drawP2pSection(cols: InfoColumns, snap: StatusSnapshot) {
        if (snap.p2pStarting) {
            // The host starts P2P in the background: its diagnostics are not populated yet.
            cols.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.starting").string, COLOR_WARN)
            return
        }

        if (P2pDiagnostics.listening && snap.p2pPeers.isNotEmpty()) {
            cols.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.peers_connected", snap.p2pPeers.size).string, COLOR_GOOD)
        } else if (P2pDiagnostics.listening) {
            cols.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.listening").string, COLOR_GOOD)
        } else {
            cols.item("permalan.status.label.state", Component.translatable("permalan.status.p2p.state_stopped").string, COLOR_BAD)
        }

        val (ntfyKey, ntfyColor) = when (P2pDiagnostics.ntfy) {
            "connected" -> "permalan.status.p2p.ntfy.connected" to COLOR_GOOD
            "connecting" -> "permalan.status.p2p.ntfy.connecting" to COLOR_WARN
            "retrying" -> "permalan.status.p2p.ntfy.retrying" to COLOR_WARN
            else -> "permalan.status.p2p.ntfy.off" to COLOR_GRAY
        }
        cols.item("permalan.status.label.notifications", Component.translatable(ntfyKey).string, ntfyColor)
    }

    private fun copyInviteActive(): Boolean {
        val snap = HostController.statusSnapshot()
        val key = Triple(snap.hosting, HostController.inviteLevelId(), snap.worldName)
        if (key != inviteKey) {
            inviteKey = key
            inviteAvailable = snap.hosting && extractCopyValue(HostController.inviteChatLine()) != null
        }
        return snap.hosting && inviteAvailable
    }

    private fun copyButtonLabel(): Component =
        if (copiedUntilMs > System.currentTimeMillis()) {
            Component.translatable("permalan.status.copied")
        } else {
            Component.translatable("permalan.status.copy_invite")
        }

    internal fun debugButtonLabel(): Component {
        val key = if (ClientSettings.debugMode) "permalan.status.debug_on" else "permalan.status.debug_off"
        return Component.translatable(key)
    }

    private fun formatTransportType(type: String): String = when (type) {
        "lan" -> "LAN"
        "p2p" -> "P2P"
        "upnp" -> "UPnP"
        "tailscale" -> "Tailscale"
        else -> type.uppercase(Locale.ROOT)
    }

    private fun formatProvider(provider: String?): String = when (provider) {
        "gdrive" -> "Google Drive"
        "gscript" -> "Google Drive"
        "gboxes" -> "Google Drive"
        "dropbox" -> "Dropbox"
        null -> "-"
        else -> provider
    }

    private fun formatLastSync(snap: StatusSnapshot): Component {
        val syncMillis = snap.lastSyncMillis ?: return Component.translatable("permalan.status.last_sync.none_session")
        val elapsedSec = ((System.currentTimeMillis() - syncMillis) / 1000L).coerceAtLeast(0L)
        val ago = when {
            elapsedSec < 5L -> Component.translatable("permalan.status.ago_now")
            elapsedSec < 60L -> Component.translatable("permalan.status.ago_seconds", elapsedSec)
            elapsedSec < 3600L -> Component.translatable("permalan.status.ago_minutes", elapsedSec / 60L)
            else -> Component.translatable("permalan.status.ago_hours", elapsedSec / 3600L)
        }
        val gen = snap.generation?.toString() ?: "-"
        val mb = snap.lastSyncBytes?.let { formatMb(it) } ?: "-"
        return Component.translatable("permalan.status.last_sync_value", ago, gen, mb)
    }

    private fun formatNextSync(snap: StatusSnapshot): Component {
        if (snap.syncing) return Component.translatable("permalan.status.syncing_now")
        val nextMs = snap.nextSyncInMillis ?: return Component.literal("-")
        if (nextMs <= 0L) return Component.translatable("permalan.status.sync_soon")
        val secs = nextMs / 1000L
        return if (secs < 60L) {
            Component.translatable("permalan.status.in_seconds", secs)
        } else {
            Component.translatable("permalan.status.in_minutes", secs / 60L, secs % 60L)
        }
    }

    private fun formatFreeSpace(st: FreeSpaceState): Component = when (st) {
        FreeSpaceState.Loading -> Component.translatable("permalan.status.free_space_loading")
        is FreeSpaceState.Loaded -> when {
            st.freeBytes != null && st.totalBytes != null ->
                Component.translatable("permalan.status.free_space_value", formatGb(st.freeBytes), formatGb(st.totalBytes))
            st.freeBytes != null ->
                Component.translatable("permalan.status.free_space_free_only", formatGb(st.freeBytes))
            else ->
                Component.translatable("permalan.status.free_space_unavailable")
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))

    private fun formatGb(bytes: Long): String =
        String.format(Locale.ROOT, "%.1f", bytes / GIB_BYTES)

    private fun extractCopyValue(component: Component?): String? {
        if (component == null) return null
        copiedText(component.style.clickEvent)?.let { return it }
        for (sibling in component.siblings) {
            val found = extractCopyValue(sibling)
            if (found != null) return found
        }
        return null
    }

    private const val COPIED_FEEDBACK_MS = 2_000L
    private const val GIB_BYTES = 1024.0 * 1024.0 * 1024.0
    private const val COLOR_VALUE = HoplineScreen.TEXT
    private const val COLOR_GOOD = HoplineScreen.GOOD
    private const val COLOR_WARN = HoplineScreen.AMBER
    private const val COLOR_BAD = HoplineScreen.ERROR
    private const val COLOR_GRAY = HoplineUi.GRAY
    private const val COLOR_DIM = 0xFFCCCCCC.toInt()
    /** The creator account of the current world when it lives on "gboxes" (each friend's own Google account). */
    private fun gboxesCreatorAccount(): dev.permalan.config.CloudAccount? {
        val cloudId = HostController.settingsContext().cloudId ?: return null
        val store = dev.permalan.client.PermaLanClient.store
        val account = store.bindingForCloud(cloudId)?.let { store.account(it.accountId) } ?: return null
        return account.takeIf { it.provider == dev.permalan.cloud.gboxes.BoxWorld.PROVIDER && dev.permalan.cloud.gboxes.BoxWorld.isCreatorKey(it.appKey) }
    }

}
