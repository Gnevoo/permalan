package dev.permalan.replica

import dev.permalan.mixin.ChunkMapAccessor
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.chunk.ImposterProtoChunk

/**
 * Until the world closes, Minecraft does not save chunks that are still being generated or that no player has come
 * near yet. A copy without them loses what their neighbours have already put in them: trees cut in half, and for the
 * replica a different world.
 */
object SkippedChunks {
    /** On the server's thread. Does not wait for the disk. */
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
                if (chunk != null && chunk.isUnsaved) map.`permalan$save`(chunk)
            }
        }
    }
}
