package dev.permalan.replica

import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement

/**
 * Where the strongholds are. A new server searches the biomes for all 128 of them with every core, and its start waits
 * behind that work; the shadow world has done it already for the same seed and the same biomes.
 */
object RingsAhead {
    interface Rings {
        fun `permalan$known`(rings: Map<String, List<ChunkPos>>)

        fun `permalan$found`(): Map<String, List<ChunkPos>>
    }

    /** By dimension and [name], while a world opens. */
    @Volatile
    private var next: Map<String, Map<String, List<ChunkPos>>> = emptyMap()

    fun of(server: MinecraftServer): Map<String, Map<String, List<ChunkPos>>> =
        server.allLevels.associate { it.dimension().toString() to (it.chunkSource.generatorState as Rings).`permalan$found`() }

    fun <T> during(rings: Map<String, Map<String, List<ChunkPos>>>, open: () -> T): T {
        next = rings
        try {
            return open()
        } finally {
            next = emptyMap()
        }
    }

    @JvmStatic
    fun fill(level: ServerLevel, state: ChunkGeneratorStructureState) {
        next[level.dimension().toString()]?.let((state as Rings)::`permalan$known`)
    }

    /** Everything the places depend on, besides the biomes of the world itself. */
    @JvmStatic
    fun name(set: Holder<StructureSet>, placement: ConcentricRingsStructurePlacement, seed: Long): String {
        val biomes = placement.preferredBiomes().stream().map { it.unwrapKey().toString() }.sorted().toList()
        return "${set.unwrapKey()} ${placement.distance()} ${placement.spread()} ${placement.count()} $seed $biomes"
    }
}
