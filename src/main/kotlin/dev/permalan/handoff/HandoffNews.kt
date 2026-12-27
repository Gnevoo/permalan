// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.chatMessage
import dev.permalan.PermaLan
import dev.permalan.replica.ForeignChunks
import java.util.UUID
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** Tells the host, once each, who can go on with the game and why somebody cannot. Server thread. */
internal object HandoffNews {
    /** What a guest's game sends after joining takes a moment. */
    const val WAIT_MILLIS = 25_000L
    private const val NAMES = 6

    private val told = HashSet<Pair<UUID, String>>()

    /** Nobody can take over: what is wrong with [c]. */
    fun obstacle(id: UUID, c: Candidate, obstacle: Obstacle) {
        if (c.connectedMs < WAIT_MILLIS || !told.add(id to obstacle.name)) return
        val mods = c.mods
        PermaLan.LOG.info(
            "Handoff: {} cannot be the next host: {} (missing {}, extra {}, free {} MB)",
            c.name, obstacle, mods?.missing, mods?.extra, c.report?.freeHeapMb,
        )
        val why = when (obstacle) {
            Obstacle.NO_REPORT, Obstacle.PROTOCOL -> Component.translatable("permalan.handoff.not_next.version", c.name)
            Obstacle.CLOUD -> Component.translatable("permalan.handoff.not_next.cloud", c.name)
            Obstacle.CHUNKS -> Component.translatable("permalan.handoff.not_next.mod", c.name)
            Obstacle.MEMORY -> Component.translatable("permalan.handoff.not_next.memory", c.name)
            Obstacle.MODS -> when {
                mods == null -> Component.translatable("permalan.handoff.not_next.version", c.name)
                mods.missing.isNotEmpty() -> Component.translatable("permalan.handoff.not_next.missing", c.name, names(mods.missing))
                else -> Component.translatable("permalan.handoff.not_next.extra", c.name, names(mods.extra))
            }
        }
        say(why)
    }

    /** This game itself cannot pass the world on to anybody. [host] is its player. */
    fun noCopies(host: UUID) {
        if (!told.add(host to Obstacle.CHUNKS.name)) return
        PermaLan.LOG.info("Handoff: another mod does not allow for a copy of the world, it goes through the cloud")
        say(Component.translatable(if (ForeignChunks.present) "permalan.handoff.host_moonrise" else "permalan.handoff.host_mod"))
    }

    /** The copy of the world on this guest's computer is up to date for the first time. */
    fun ready(id: UUID, name: String, mods: HostMods?) {
        if (!told.add(id to "ready")) return
        told.remove(id to "failed")
        say(Component.translatable("permalan.handoff.next_ready", name))
        val changed = mods?.changed.orEmpty()
        if (changed.isEmpty()) return
        PermaLan.LOG.info("Handoff: {} has other versions of {}", name, changed)
        say(Component.translatable("permalan.handoff.next_versions", name, names(changed.map { "${it.id} (${it.cloudVersion} → ${it.localVersion})" })))
    }

    /** The copy on this guest's computer is gone or never came to be. It is tried again later. */
    fun failed(id: UUID, name: String, reason: String? = null) {
        told.remove(id to "ready")
        val key = if (reason == LinkMessages.NO_ROOM) "permalan.handoff.not_next.disk" else "permalan.handoff.next_failed"
        if (told.add(id to "failed")) say(Component.translatable(key, name))
    }

    fun reset() = told.clear()

    private fun names(all: List<String>): String =
        all.take(NAMES).joinToString(", ") + if (all.size > NAMES) "… (+${all.size - NAMES})" else ""

    private fun say(text: Component) {
        val mc = Minecraft.getInstance()
        mc.execute { mc.chatMessage(Component.literal("[PermaLAN] ").append(text)) }
    }
}
