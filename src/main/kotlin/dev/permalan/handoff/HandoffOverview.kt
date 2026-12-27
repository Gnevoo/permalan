// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.replica.ByteIn
import dev.permalan.replica.ByteOut

/** How far the next host is. [id] is what goes over the network. */
enum class CopyStage(val id: Int) {
    /** This world does not want it. */
    OFF(0),
    NOBODY(1),

    /** There is no copy in the cloud yet that the next host could start from. */
    WAITING(2),

    /** The amount is per cent. */
    DOWNLOADING(3),
    OPENING(4),

    /** The amount is what is left to do. */
    CATCHING_UP(5),

    /** The game can go on there, but the modpack's data still has to be loaded for it. */
    SLOW(6),
    READY(7),
}

/** What a player is for the next change of host. */
enum class Fitness(val id: Int) {
    ABLE(0),

    /** Has just joined. */
    CHECKING(1),
    VERSION(2),
    CLOUD(3),
    CHUNKS(4),
    MODS(5),
    MEMORY(6),
    DISK(7),

    /** Its copy has failed. It gets another one later. */
    FAILED(8);

    companion object {
        fun of(obstacle: Obstacle?, justJoined: Boolean): Fitness = when (obstacle) {
            null -> ABLE
            Obstacle.NO_REPORT -> if (justJoined) CHECKING else VERSION
            Obstacle.PROTOCOL -> VERSION
            Obstacle.CLOUD -> CLOUD
            Obstacle.CHUNKS -> CHUNKS
            Obstacle.MODS -> MODS
            Obstacle.MEMORY -> MEMORY
        }
    }
}

/** All there is to see about the next host, the same for everybody in the world. The host sends it when it changes. */
data class HandoffOverview(
    val host: String,
    val next: String?,
    val stage: CopyStage,
    val amount: Int = 0,
    val preferred: List<String> = emptyList(),
    val guests: List<Guest> = emptyList(),
) {
    data class Guest(val name: String, val fitness: Fitness)

    fun encode(): ByteArray = ByteOut().utf(host).utf(next ?: "").u8(stage.id).varInt(amount.coerceAtLeast(0)).also { out ->
        out.varInt(minOf(preferred.size, MOST_NAMES))
        preferred.take(MOST_NAMES).forEach { out.utf(it) }
        out.varInt(minOf(guests.size, MOST_NAMES))
        guests.take(MOST_NAMES).forEach { out.utf(it.name).u8(it.fitness.id) }
    }.toByteArray()

    companion object {
        private const val MOST_NAMES = 100

        /** Null when it is not understood: a host with another version may say more, or something else. */
        fun decode(data: ByteArray): HandoffOverview? = try {
            ByteIn(data).run {
                val host = utf()
                val next = utf().ifEmpty { null }
                val stage = u8().let { id -> CopyStage.entries.first { it.id == id } }
                val amount = varInt()
                val preferred = List(count()) { utf() }
                val guests = List(count()) { Guest(utf(), u8().let { id -> Fitness.entries.firstOrNull { it.id == id } ?: Fitness.FAILED }) }
                HandoffOverview(host, next, stage, amount, preferred, guests)
            }
        } catch (_: Exception) {
            null
        }

        private fun ByteIn.count(): Int = varInt().also { require(it in 0..MOST_NAMES) }

        /** In the world this player is in, as a host or as a guest. Null outside of PermaLAN's worlds. */
        val current: HandoffOverview? get() = SuccessorService.overview ?: PeerReporter.overview
    }
}
