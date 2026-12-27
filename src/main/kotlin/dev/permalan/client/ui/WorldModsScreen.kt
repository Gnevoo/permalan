// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client.ui

import dev.hopline.client.ui.HoplineScreen
import dev.hopline.client.ui.HoplineUi
import dev.hopline.client.ui.wrapLines
import dev.hopline.compat.show
import dev.hopline.mods.InstalledMods
import dev.hopline.mods.ModSync
import dev.hopline.mods.SharedMod
import dev.hopline.mods.SharedModList
import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.mods.ModListAuthority
import dev.permalan.mods.WorldMods
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/**
 * What friends can download to play in this world. Modrinth has most mods; the others only reach them if somebody who
 * may manage the world's mods agrees to store the files in its cloud.
 */
class WorldModsScreen(
    private val parent: Screen?,
    private val backend: StorageBackend,
    private val cloudId: String,
) : HoplineScreen(Component.translatable("permalan.world_mods.title")) {
    private enum class Step { LOADING, SHOWN, STORING }

    /** [unknown]: not on Modrinth. [stored]: how many of those are already in the cloud. */
    private class State(val list: SharedModList, val published: Boolean, val unknown: List<SharedMod>, val stored: Int, val allowed: Boolean)

    private var step = Step.LOADING
    private var started = false
    private var state: State? = null
    private var message: Component? = null

    @Volatile
    private var sent = 0L

    override fun init() {
        if (!started) {
            started = true
            work(null, ::load)
        }
        val now = state?.takeIf { step == Step.SHOWN && it.allowed && it.stored < it.unknown.size }
        if (now != null) {
            addRenderableWidget(
                Button.builder(Component.translatable("permalan.world_mods.store", now.unknown.size, mb(now.unknown))) { store() }
                    .bounds(width / 2 - 155, height - 28, 200, HoplineUi.BUTTON_HEIGHT).build(),
            )
        }
        addRenderableWidget(
            Button.builder(Component.translatable("permalan.mods.back")) { onClose() }
                .bounds(if (now != null) width / 2 + 51 else width / 2 - 52, height - 28, 104, HoplineUi.BUTTON_HEIGHT).build(),
        )
    }

    private fun worldMods() = WorldMods.of(Minecraft.getInstance().gameDirectory.toPath(), backend, cloudId)

    private fun load(): State {
        val published = worldMods().read()
        val list = published?.list ?: WorldMods.installed()
        val unknown = unknownOf(list)
        return State(
            list, published != null, unknown, unknown.count { it.sha512 in published?.stored.orEmpty() },
            ModListAuthority.current.canManageMods(backend, cloudId),
        )
    }

    private fun unknownOf(list: SharedModList): List<SharedMod> = ModSync.onModrinth(list.mods).let { known -> list.mods.filter { it.sha512 !in known } }

    private fun store() {
        sent = 0
        step = Step.STORING
        rebuildWidgets()
        work(Component.translatable("permalan.world_mods.stored")) {
            // The world's list decides which mods, not what this game has besides: a guest with permission can do this too.
            val list = worldMods().read()?.list ?: WorldMods.installed()
            val jars = InstalledMods.jars().associate { it.file.fileName.toString() to it.file }
            val files = WorldMods.installed().mods.associate { it.sha512 to jars.getValue(it.file) }
            val unknown = unknownOf(list)
            val here = unknown.filter { it.sha512 in files }
            // The world's own copies need room too.
            if (here.sumOf { it.size } > backend.quota().let { it.freeBytes - it.totalBytes / 10 }) throw NoRoom()
            worldMods().store(list, here.map { it to files.getValue(it.sha512) }) { sent = it } ?: throw IllegalStateException("not allowed")
            State(list, true, unknown, here.size, true)
        }
    }

    private class NoRoom : Exception("not enough room in the cloud")

    private fun work(done: Component?, action: () -> State) {
        Thread({
            val result = runCatching(action)
            Minecraft.getInstance().execute {
                result.onSuccess {
                    state = it
                    message = done
                }.onFailure {
                    PermaLan.LOG.warn("The world's mod files: {}", it.toString())
                    message = Component.translatable(if (it is NoRoom) "permalan.world_mods.no_room" else "permalan.world_mods.failed")
                }
                step = Step.SHOWN
                rebuildWidgets()
            }
        }, "PermaLAN-World-Mods").apply { isDaemon = true }.start()
    }

    private fun lines(): List<Pair<Component, Int>> {
        if (step == Step.LOADING) return listOf(Component.translatable("permalan.settings.loading") to MUTED)
        val lines = ArrayList<Pair<Component, Int>>()
        state?.let { now ->
            lines.add(
                if (now.published) Component.translatable("permalan.world_mods.published", now.list.mods.size) to TEXT
                else Component.translatable("permalan.world_mods.not_published") to AMBER,
            )
            if (now.unknown.isEmpty()) {
                lines.add(Component.translatable("permalan.world_mods.all_on_modrinth") to GOOD)
            } else {
                val names = now.unknown.take(SHOWN_NAMES).joinToString(", ") { it.name } + if (now.unknown.size > SHOWN_NAMES) "…" else ""
                lines.add(Component.translatable("permalan.world_mods.unknown", now.unknown.size, names) to HoplineUi.ORANGE)
                lines.add(
                    if (now.stored == now.unknown.size) Component.translatable("permalan.world_mods.in_cloud") to GOOD
                    else Component.translatable("permalan.world_mods.store_hint") to MUTED,
                )
            }
            if (!now.allowed) lines.add(Component.translatable("permalan.world_mods.not_allowed") to MUTED)
        }
        if (step == Step.STORING) lines.add(Component.translatable("permalan.world_mods.storing", sent / MB) to TEXT)
        message?.takeIf { step == Step.SHOWN }?.let { lines.add(it to TEXT) }
        return lines
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.render(guiGraphics, mouseX, mouseY, partialTick)
        guiGraphics.drawCenteredString(font, title, width / 2, 12, TEXT)
        var y = 34
        for ((text, color) in lines()) {
            for (line in font.wrapLines(text, (width - 40).coerceAtMost(340))) {
                guiGraphics.drawString(font, line, width / 2 - font.width(line) / 2, y, color, false)
                y += 10
            }
            y += 6
        }
    }

    override fun onClose() {
        Minecraft.getInstance().show(parent)
    }

    private companion object {
        const val MB = 1024L * 1024
        const val SHOWN_NAMES = 12

        fun mb(mods: List<SharedMod>): String = String.format(java.util.Locale.ROOT, "%.1f MB", mods.sumOf { it.size } / MB.toDouble())
    }
}
