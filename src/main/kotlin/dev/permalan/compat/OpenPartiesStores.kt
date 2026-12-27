// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import net.minecraft.server.MinecraftServer

/**
 * Open Parties and Claims writes parties and claimed chunks every few minutes and when the server has stopped. By then
 * the next host has had its copy for a while.
 */
object OpenPartiesStores {
    private const val PACKAGE = "xaero.pac.common.server"
    private const val LONGEST_NANOS = 1_000_000_000L
    private const val WRITING_MILLIS = 2_000L

    private class Access(val data: Method, val stores: List<Method>, val save: Method, val writer: Method, val queue: Method)

    private val access: Access? by lazy {
        try {
            val data = Class.forName("$PACKAGE.ServerData")
            Access(
                Class.forName("$PACKAGE.IOpenPACMinecraftServer").getMethod("getXaero_OPAC_ServerData"),
                listOf("getPartyManagerIO", "getPlayerConfigsIO", "getPlayerClaimInfoManagerIO").map { data.getMethod(it) },
                Class.forName("$PACKAGE.io.ObjectManagerIO").getMethod("save"),
                data.getMethod("getIoThreadWorker"),
                Class.forName("$PACKAGE.io.IOThreadWorker").getMethod("getFuture", Supplier::class.java),
            )
        } catch (_: ClassNotFoundException) {
            null
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: claimed chunks and parties are only copied when Open Parties and Claims saves them itself: {}", e.toString())
            null
        }
    }

    /** Server thread. [all]: also what it would rather leave for later, and not before it is on the disk. */
    fun save(server: MinecraftServer, all: Boolean) {
        val access = access ?: return
        val data = access.data.invoke(server) ?: return // not started yet
        if (all) postponed(data)
        val end = System.nanoTime() + LONGEST_NANOS
        for (store in access.stores) {
            val io = store.invoke(data)
            // False when it has spent its share of the server's time.
            while (access.save.invoke(io) == false && all && System.nanoTime() < end) Thread.onSpinWait()
        }
        if (all) (access.queue.invoke(access.writer.invoke(data), Supplier { null }) as CompletableFuture<*>).get(WRITING_MILLIS, TimeUnit.MILLISECONDS)
    }

    /** Newer versions put off players with very many claims until the server stops. */
    private fun postponed(data: Any) {
        val players = data.javaClass.getMethod("getServerClaimsManager").invoke(data).let { it.javaClass.getMethod("getPlayerClaimInfoManager").invoke(it) }
        val waiting = players.javaClass.methods.firstOrNull { it.name == "getSavePostponedFor" && it.parameterCount == 0 } ?: return
        if ((waiting.invoke(players) as Collection<*>).isEmpty()) return
        players.javaClass.methods.first { it.name == "preparePostponedSaves" }.invoke(players, data)
    }
}
