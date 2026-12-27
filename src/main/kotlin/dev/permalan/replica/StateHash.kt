// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLongArray
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState

/** 64-bit hash of a block state's text. Numeric ids are only a cache key: with mods they change between launches. */
object StateHash {
    private val byName = ConcurrentHashMap<String, Long>()

    @Volatile
    private var byId = AtomicLongArray(0)

    @JvmStatic
    fun name(state: BlockState): String = BlockStateParser.serialize(state)

    @JvmStatic
    fun of(state: BlockState): Long {
        val id = Block.getId(state)
        if (id < 0) return ofName(name(state))
        var cache = byId
        if (id >= cache.length()) cache = grow(id)
        val known = cache.get(id)
        if (known != 0L) return known
        return ofName(name(state)).also { cache.set(id, it) }
    }

    @JvmStatic
    fun ofName(name: String): Long = byName.computeIfAbsent(name, ::compute)

    @Synchronized
    private fun grow(id: Int): AtomicLongArray {
        val old = byId
        if (id < old.length()) return old
        val new = AtomicLongArray(maxOf(id + 1, old.length() * 2, Block.BLOCK_STATE_REGISTRY.size()))
        for (i in 0 until old.length()) new.set(i, old.get(i))
        byId = new
        return new
    }

    /** FNV-1a and the final mix of murmur3. Never 0, which means "not computed" in the cache. */
    private fun compute(name: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (b in name.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
        h = (h xor (h ushr 33)) * -0xae502812aa7333L
        h = (h xor (h ushr 33)) * -0x3b314601e57a13adL
        h = h xor (h ushr 33)
        return if (h == 0L) 1 else h
    }
}
