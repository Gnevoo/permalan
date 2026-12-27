// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGenerator
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement

/**
 * Where the strongholds are. A new server searches the biomes for all 128 of them with every core, and its start waits
 * behind that work; the shadow world has done it already for the same seed and the same biomes.
 */
object RingsAhead {
    /** By dimension and [name], while a world opens. */
    @Volatile
    private var next: Map<String, Map<String, List<ChunkPos>>> = emptyMap()

    fun of(server: MinecraftServer): Map<String, Map<String, List<ChunkPos>>> =
        server.allLevels.associate { it.dimension().toString() to (it.chunkSource.generatorState as Rings).`permalan$found`() }

    fun <T> during(rings: Map<String, Map<String, List<ChunkPos>>>, open: () -> T): T {
        PermaLan.LOG.info("Handoff: the places of {} kinds of strongholds are known", rings.values.sumOf { it.size })
        next = rings
        try {
            return open()
        } finally {
            next = emptyMap()
        }
    }

    @JvmStatic
    fun fill(level: ServerLevel, generator: ChunkGenerator, state: ChunkGeneratorStructureState) {
        val known = next[level.dimension().toString()] ?: sameLand(level, generator) ?: return
        (state as Rings).`permalan$known`(known)
    }

    /** Moonlight, for one, makes itself a dimension where nothing is ever generated, with the generator of the overworld. */
    private fun sameLand(level: ServerLevel, generator: ChunkGenerator): Map<String, List<ChunkPos>>? =
        level.server.allLevels.firstOrNull { it !== level && it.chunkSource.generator === generator }
            ?.let { (it.chunkSource.generatorState as Rings).`permalan$found`() }

    @JvmStatic
    fun missing(name: String, known: Set<String>) {
        PermaLan.LOG.info("Handoff: the places of {} are searched for again, only known: {}", name.take(400), known.joinToString { it.take(400) })
    }

    /** Everything the places depend on, besides the biomes of the world itself. */
    @JvmStatic
    fun name(set: Holder<StructureSet>, placement: ConcentricRingsStructurePlacement, seed: Long): String {
        val biomes = placement.preferredBiomes().stream().map { it.unwrapKey().toString() }.sorted().toList()
        return "${set.unwrapKey()} ${placement.distance()} ${placement.spread()} ${placement.count()} $seed $biomes"
    }
}
