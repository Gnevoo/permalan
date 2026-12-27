// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.compat.currentScreen
import dev.permalan.PermaLan
import dev.permalan.cloud.CasResult
import dev.permalan.cloud.StorageBackend
import dev.hopline.skins.SkinService
import dev.permalan.world.WorldSettings
import dev.permalan.world.WorldSettingsApplier
import dev.permalan.world.WorldSettingsStore
import dev.permalan.world.toSkinSettings
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component

/**
 * The async world-settings flow shared by the settings screens: read or CAS-write `settings.json`
 * on a daemon thread, apply a saved copy on the integrated server, and hand each outcome back to
 * the client thread. Every client-thread callback runs only while [Screen] is still the current one.
 */
internal object SettingsSync {

    /** The status text for a failed load. */
    fun loadFailed(e: Exception): Component = Component.translatable(
        "permalan.settings.load_failed",
        e.message ?: e.javaClass.simpleName,
    )

    /** The status text for a failed save. */
    fun saveFailed(e: Exception): Component = Component.translatable(
        "permalan.settings.save_failed",
        e.message ?: e.javaClass.simpleName,
    )

    /**
     * Reads the settings on a daemon thread named [threadName]. [onRead] runs on that thread right
     * after the read; [onLoaded] or [onFailed] run on the client thread. A failure is logged with
     * [failureLog] (one `{}` for the message).
     */
    fun load(
        screen: Screen,
        backend: StorageBackend,
        cloudId: String,
        threadName: String,
        failureLog: String,
        onRead: (WorldSettings) -> Unit,
        onLoaded: (WorldSettings, String?) -> Unit,
        onFailed: (Exception) -> Unit,
    ) {
        val mc = Minecraft.getInstance()
        Thread({
            try {
                val (settings, etag) = WorldSettingsStore.read(backend, cloudId)
                onRead(settings)
                mc.execute {
                    if (mc.currentScreen !== screen) return@execute
                    onLoaded(settings, etag)
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn(failureLog, e.message)
                mc.execute {
                    if (mc.currentScreen !== screen) return@execute
                    onFailed(e)
                }
            }
        }, threadName).apply { isDaemon = true }.start()
    }

    /**
     * Saves on a daemon thread named [threadName]: [prepare] builds the settings to write (on that
     * thread), then a CAS write against [expectedEtag] (also read on that thread).
     * - Written: [onStored] (worker thread); with a running [server], the settings are applied on
     *   the server thread and [onApplied] gets the unresolved names; otherwise [onSaved] runs.
     * - Conflict: the current settings are read again, [onStored] runs, then [onConflict].
     * - Any exception: logged with [failureLog], then [onFailed].
     */
    fun save(
        screen: Screen,
        backend: StorageBackend,
        cloudId: String,
        server: IntegratedServer?,
        expectedEtag: () -> String?,
        threadName: String,
        failureLog: String,
        prepare: () -> WorldSettings,
        onStored: (WorldSettings) -> Unit,
        onApplied: (saved: WorldSettings, etag: String, unresolved: List<String>) -> Unit,
        onSaved: (saved: WorldSettings, etag: String) -> Unit,
        onConflict: (reloaded: WorldSettings, etag: String?) -> Unit,
        onFailed: (Exception) -> Unit,
    ) {
        val mc = Minecraft.getInstance()
        Thread({
            try {
                val toSave = prepare()
                when (val result = WorldSettingsStore.write(backend, cloudId, toSave, expectedEtag())) {
                    is CasResult.Ok -> {
                        onStored(toSave)
                        if (server != null && !server.isStopped) {
                            server.execute {
                                val unresolved = WorldSettingsApplier.apply(server, toSave)
                                dev.permalan.client.HostController.priorityHosts = toSave.priorityHosts
                                dev.permalan.client.HostController.fastHandoff = toSave.fastHandoff
                                dev.permalan.client.HostController.ignoredMods = toSave.ignoredMods
                                SkinService.applySettings(server, toSave.toSkinSettings())
                                mc.execute {
                                    if (mc.currentScreen !== screen) return@execute
                                    onApplied(toSave, result.etag, unresolved)
                                }
                            }
                        } else {
                            mc.execute {
                                if (mc.currentScreen !== screen) return@execute
                                onSaved(toSave, result.etag)
                            }
                        }
                    }
                    is CasResult.Conflict -> {
                        val (reloaded, newEtag) = WorldSettingsStore.read(backend, cloudId)
                        if (server != null && !server.isStopped) {
                            dev.permalan.client.HostController.priorityHosts = reloaded.priorityHosts
                            dev.permalan.client.HostController.fastHandoff = reloaded.fastHandoff
                            dev.permalan.client.HostController.ignoredMods = reloaded.ignoredMods
                        }
                        onStored(reloaded)
                        mc.execute {
                            if (mc.currentScreen !== screen) return@execute
                            onConflict(reloaded, newEtag)
                        }
                    }
                }
            } catch (e: Exception) {
                PermaLan.LOG.warn(failureLog, e.message)
                mc.execute {
                    if (mc.currentScreen !== screen) return@execute
                    onFailed(e)
                }
            }
        }, threadName).apply { isDaemon = true }.start()
    }
}
