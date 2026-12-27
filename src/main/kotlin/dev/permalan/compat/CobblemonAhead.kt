// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.util.AbstractMap
import java.util.AbstractSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.server.packs.resources.PreparableReloadListener
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.resources.ResourceLocation

/**
 * Cobblemon keeps its species, moves and the like once for the whole game. When the next host loads the world's data
 * ahead, they are replaced while that player still plays with them as a guest: a PC opened just then found no species
 * and the game crashed. So the game waits while a registry is replaced, but not while its files are read, which takes
 * seconds: each registry lists its files, reads them one after the other and then replaces everything.
 */
object CobblemonAhead {
    private const val OWNER = "com.cobblemon.mod."
    private const val HITCH_MILLIS = 250L

    /** Should Cobblemon itself need the game's thread meanwhile. */
    private const val LONGEST_MILLIS = 2_000L

    /** Slow, and never missing: they go to the script engine of the battles or change species that are there already. */
    private val HARMLESS = listOf("showdown", "species_additions", "bag_items", "held_items")

    private val current = ThreadLocal<Turn>()

    fun concerns(listener: PreparableReloadListener): Boolean = listener.javaClass.name.startsWith(OWNER)

    fun resources(resources: ResourceManager): ResourceManager = Watched(resources)

    fun executor(usual: Executor): Executor = Executor { task ->
        usual.execute {
            val turn = Turn()
            current.set(turn)
            try {
                task.run()
            } finally {
                current.remove()
                turn.end()
            }
        }
    }

    /**
     * The moves are forgotten first, and only come back after the script engine of the battles has gone through them,
     * which takes seconds. The old ones stay until then: see `CobblemonMovesMixin`. True if [moves] is not to be
     * cleared now.
     */
    @JvmStatic
    fun keepsForNow(moves: MutableMap<*, *>): Boolean = current.get()?.later?.add(moves) == true

    /** The new moves are ready to take the place of the old ones. */
    @JvmStatic
    fun replaceNow() {
        val turn = current.get() ?: return
        val old = turn.later.toList()
        turn.later.clear()
        if (old.isEmpty()) return
        turn.begin()
        old.forEach { it.clear() }
    }

    private class Turn {
        val later = ArrayList<MutableMap<*, *>>()
        private var release: CountDownLatch? = null
        private var since = 0L
        var what = ""

        fun begin() {
            val mc = Minecraft.getInstance()
            if (release != null || later.isNotEmpty() || mc.isSameThread || HARMLESS.any { it in what }) return
            val held = CountDownLatch(1)
            val go = CountDownLatch(1)
            release = go
            mc.execute {
                held.countDown()
                go.await(LONGEST_MILLIS, TimeUnit.MILLISECONDS)
            }
            while (!held.await(200, TimeUnit.MILLISECONDS)) if (!mc.isRunning) break
            since = System.nanoTime()
        }

        fun end() {
            val r = release ?: return
            release = null
            r.countDown()
            val millis = (System.nanoTime() - since) / 1_000_000
            if (millis > HITCH_MILLIS) PermaLan.LOG.info("Replica: Cobblemon's {} held the game for {} ms", what, millis)
        }
    }

    private class Watched(private val inner: ResourceManager) : ResourceManager by inner {
        //? if >=26.3 {
        /*override fun listResources(path: String, filter: ResourceManager.Selector): Map<ResourceLocation, Resource> {
        *///?} else
        override fun listResources(path: String, filter: java.util.function.Predicate<ResourceLocation>): Map<ResourceLocation, Resource> {
            val turn = current.get() ?: return inner.listResources(path, filter)
            turn.end() // the registry before this one is done
            turn.what = path
            return UntilRead(inner.listResources(path, filter), turn::begin)
        }
    }

    /** Says when somebody has gone through all of it. */
    private class UntilRead<K, V>(private val inner: Map<K, V>, private val read: () -> Unit) : AbstractMap<K, V>() {
        override fun containsKey(key: K) = inner.containsKey(key)

        override fun get(key: K): V? = inner[key]

        override val entries: MutableSet<MutableMap.MutableEntry<K, V>> = object : AbstractSet<MutableMap.MutableEntry<K, V>>() {
            override val size: Int get() = inner.size

            override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> {
                @Suppress("UNCHECKED_CAST")
                val all = inner.entries.iterator() as MutableIterator<MutableMap.MutableEntry<K, V>>
                return object : MutableIterator<MutableMap.MutableEntry<K, V>> by all {
                    override fun hasNext(): Boolean = all.hasNext().also { if (!it) read() }
                }
            }
        }
    }
}
