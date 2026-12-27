// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.PermaLan
import dev.permalan.hooks.Hooks
import dev.permalan.replica.ForeignChunks
import kotlin.concurrent.thread

/**
 * What this game allows for. The fast change of host needs many places inside Minecraft, and any other mod may have put
 * something of its own in one of them. Then only what needs that place is left out, and the rest goes on.
 */
object Reach {
    enum class Need {
        /** To keep a copy of somebody else's world, or let others have one of this. Without it the world goes through the cloud. */
        COPY,

        /** To stay in the game while the host changes. Without it there is a loading screen. */
        STAY,

        /** To get on with some other mod, or for looks. */
        NOTHING,
    }

    private const val PACKAGE = "dev.permalan.mixin."

    private val stay = setOf(
        "BetweenHostsMixin", "ConnectScreenAccessor", "CurtainMixin", "HolderReferenceMixin", "KeptConfigsMixin", "KeptSyncedConfigsMixin",
        "MinecraftLoopAccessor", "MinecraftScreenAccessor", "TasksAccessor",
    )
    private val nothing = setOf("CarpetLeavingMixin", "ChatComponentMixin", "ClientSortMixin", "EmiTabsMixin", "JeiStarterMixin", "MinecraftTitleMixin", "PowahWikiMixin", "ReiReloadMixin", "SeamlessForgivingMixin", "SystemReportMixin", "UnloadOnceMixin")
    internal val named get() = stay + nothing
    private val otherMods = listOf("Cobblemon", "FarHorizon", "Rct", "Same", "Xaero")

    /** One that nobody has thought of here counts as needed. */
    internal fun need(mixin: String): Need {
        val name = mixin.removePrefix(PACKAGE)
        return when {
            name in nothing || otherMods.any(name::startsWith) -> Need.NOTHING
            name in stay || name.startsWith("Seamless") -> Need.STAY
            else -> Need.COPY
        }
    }

    private val lost: Set<Need> by lazy {
        val missing = try {
            Hooks.missing(Reach::class.java.classLoader) { need(it) != Need.NOTHING }
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Handoff: it is not known whether other mods are in the way", e)
            return@lazy setOf(Need.COPY, Need.STAY)
        }
        missing.forEach { (mixin, places) ->
            PermaLan.LOG.warn("Handoff: {} is not in {}; without it {}", mixin.removePrefix(PACKAGE), places.joinToString("; "), without(need(mixin)))
        }
        missing.keys.mapTo(HashSet(), ::need)
    }

    private fun without(need: Need) = if (need == Need.STAY) "the change of host has a loading screen" else "the world goes through the cloud"

    /** The first time it takes a moment, see [ahead]. */
    val copies: Boolean get() = !ForeignChunks.present && Need.COPY !in lost

    val stays: Boolean get() = Need.STAY !in lost

    /** Finds out before anybody asks. */
    fun ahead() {
        thread(name = "PermaLAN-Reach", isDaemon = true) { lost.size }
    }
}
