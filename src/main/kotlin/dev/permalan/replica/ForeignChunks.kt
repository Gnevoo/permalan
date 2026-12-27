// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import net.minecraft.server.MinecraftServer

/**
 * Moonrise replaces everything that loads, keeps and stores chunks; Minecraft's own ways are empty there or throw. What
 * the host changes cannot be followed with it, and neither can a copy of the world be kept. The world goes through the
 * cloud, as before 1.4.0.
 */
object ForeignChunks {
    private const val MAX_SECONDS = 20L

    private val storage: Class<*>? = runCatching {
        Class.forName("ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO", false, ForeignChunks::class.java.classLoader)
    }.getOrNull()

    val present: Boolean get() = storage != null

    /**
     * Done when what has been saved so far is in the files, and failed when that cannot be known: it also waits for
     * chunks that are being read, and with players on the move there may always be some.
     */
    fun written(server: MinecraftServer): CompletableFuture<*> {
        val done = CompletableFuture<Unit>()
        thread(name = "PermaLAN-ForeignChunks", isDaemon = true) {
            try {
                storage!!.getMethod("flush", MinecraftServer::class.java).invoke(null, server)
                done.complete(Unit)
            } catch (e: Throwable) {
                done.completeExceptionally(e)
            }
        }
        return done.orTimeout(MAX_SECONDS, TimeUnit.SECONDS)
    }
}
