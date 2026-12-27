// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.ConcurrentHashMap
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.state.BlockState

/** The inverse of [StateHash.name]. */
object BlockNames {
    private val states = ConcurrentHashMap<String, BlockState>()

    fun parse(name: String): BlockState = states[name] ?: try {
        //? if >=1.21.2 {
        /*BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, name, false).blockState()
        *///?} else {
        BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), name, false).blockState()
        //?}
    } catch (e: com.mojang.brigadier.exceptions.CommandSyntaxException) {
        throw WireException("Unknown block $name")
    }.also { states[name] = it }

    fun section(chunk: net.minecraft.nbt.CompoundTag, y: Int): SectionOps? {
        val (names, indexes) = ChunkNbt.blocks(chunk, y) ?: return null
        val palette = names.map(::parse)
        return SectionOps().also { out -> indexes.forEachIndexed { i, index -> out[i] = palette.getOrElse(index) { palette[0] } } }
    }
}
