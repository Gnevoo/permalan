package dev.permalan.replica

import dev.permalan.mixin.ChunkMapAccessor
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.ImposterProtoChunk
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

    /** On the server's thread, with decoration paused. Does not wait for the disk. */
    fun save(server: MinecraftServer) {
        for (level in server.allLevels) {
            val map = level.chunkSource.chunkMap as ChunkMapAccessor
            for (holder in map.`permalan$chunks`().values) {
                //? if >=1.21 {
                val latest = holder.latestChunk
                //?} else {
                /*val latest = holder.lastAvailable
                *///?}
                // A finished chunk that is only loaded for its neighbours is wrapped, and the wrapper is never saved.
                val chunk = if (latest is ImposterProtoChunk) latest.wrapped else latest
                if (chunk != null && chunk.isUnsaved && carved(chunk)) map.`permalan$save`(chunk)
            }
        }
    }
}
