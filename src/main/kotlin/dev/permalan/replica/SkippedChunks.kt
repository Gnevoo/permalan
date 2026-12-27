// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.mixin.ChunkMapAccessor
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ChunkHolder
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.ImposterProtoChunk
import net.minecraft.world.level.chunk.LevelChunk
//? if >=1.20.5 {
import net.minecraft.world.level.chunk.status.ChunkStatus
//?} else
/*import net.minecraft.world.level.chunk.ChunkStatus*/

/**
 * Until the world closes, Minecraft does not save chunks that are still being generated or that no player has come
 * near yet. A copy without them loses what their neighbours have already put in them: trees cut in half, and for the
 * replica a different world.
 */
object SkippedChunks {
    /** How far from a loaded chunk others are kept for it, and one more. */
    private const val EDGE = 12

    /**
     * Before this point nothing but the chunk's own generation writes in it, on another thread and maybe right now;
     * without it the chunk comes out the same again. From here on only decoration does, which waits for the caller.
     */
    private fun carved(chunk: ChunkAccess): Boolean =
        //? if >=26.3 {
        /*chunk.persistedStatus.isOrAfter(ChunkStatus.TERRAIN)
        *///?} else if >=1.21 {
        chunk.persistedStatus.isOrAfter(ChunkStatus.CARVERS)
        //?} else
        /*chunk.status.isOrAfter(ChunkStatus.CARVERS)*/

    /** Which structures begin here is known, and in a modpack finding that out takes longer than all the rest. */
    private fun begun(chunk: ChunkAccess): Boolean =
        //? if >=1.21 {
        chunk.persistedStatus.isOrAfter(ChunkStatus.STRUCTURE_STARTS)
        //?} else
        /*chunk.status.isOrAfter(ChunkStatus.STRUCTURE_STARTS)*/

    /**
     * All chunks in memory. With C2ME the map only has those that are fully loaded, and not even finished ones at the
     * edge that something has just flowed into; it does give the others when asked for them one by one.
     */
    private fun holders(map: ChunkMapAccessor): List<ChunkHolder> {
        val chunks = map.`permalan$chunks`()
        val out = ArrayList(chunks.values)
        val near = LongOpenHashSet()
        for (at in chunks.keys) {
            val x = at.toInt()
            val z = (at shr 32).toInt()
            for (dz in -EDGE..EDGE) for (dx in -EDGE..EDGE) near.add(((z + dz).toLong() shl 32) or ((x + dx).toLong() and 0xFFFFFFFFL))
        }
        for (at in near) if (!chunks.containsKey(at)) map.`permalan$chunk`(at)?.let(out::add)
        return out
    }

    private fun latest(holder: ChunkHolder): ChunkAccess? = try {
        //? if >=1.21 {
        holder.latestChunk
        //?} else {
        /*holder.lastAvailable
        *///?}
    } catch (_: NullPointerException) {
        null // C2ME: not even read from the disk yet
    }

    /**
     * Finished chunks with something new, on the server's thread. When it is asked to save, the game itself leaves out
     * those it has stored less than 10 s ago (up to 1.21.1), and Smooth Chunk Save all of them.
     */
    fun saveFinished(server: MinecraftServer) {
        if (ForeignChunks.present) return // it leaves nothing out
        for (level in server.allLevels) {
            // Also for worlds that are not passed on: without it, those chunks are saved a little later.
            val map = level.chunkSource.chunkMap as? ChunkMapAccessor ?: continue
            for (holder in ArrayList(map.`permalan$chunks`().values)) {
                val latest = latest(holder)
                val chunk = if (latest is ImposterProtoChunk) latest.wrapped else latest
                if (chunk is LevelChunk && chunk.isUnsaved) map.`permalan$save`(chunk)
            }
        }
    }

    /** On the server's thread, with decoration paused; [still] when nothing at all is being generated. Does not wait for the disk. */
    fun save(server: MinecraftServer, still: Boolean = false) {
        if (ForeignChunks.present) return
        for (level in server.allLevels) {
            val map = level.chunkSource.chunkMap as ChunkMapAccessor
            for (holder in holders(map)) {
                val latest = latest(holder)
                // A finished chunk that is only loaded for its neighbours is wrapped, and the wrapper is never saved.
                val chunk = if (latest is ImposterProtoChunk) latest.wrapped else latest
                if (chunk != null && chunk.isUnsaved && (carved(chunk) || still && begun(chunk))) map.`permalan$save`(chunk)
            }
        }
    }
}
