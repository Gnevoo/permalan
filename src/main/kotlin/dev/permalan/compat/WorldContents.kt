// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.compat.OldRegistries.references
import dev.permalan.compat.OldRegistries.registryOrNull
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import java.util.stream.Collectors
import net.minecraft.core.Registry
import net.minecraft.core.RegistryAccess
import net.minecraft.resources.ResourceKey

//? if >=1.20.5 {
import net.minecraft.world.item.crafting.RecipeHolder
private typealias AnyRecipe = RecipeHolder<*>
//?} else
//private typealias AnyRecipe = net.minecraft.world.item.crafting.Recipe<*>

/** What a world's data packs give to a player who is in it, to tell whether another world has exactly the same. */
class WorldContents(val registries: RegistryAccess, recipes: Collection<Any>) {
    private val recipes: Map<Any, AnyRecipe> = recipes.map { it as AnyRecipe }.associateBy { recipeId(it) }

    val recipeCount: Int get() = recipes.size

    private val numbered = NumberedRecipes.mods(this.recipes.keys)

    /**
     * Read now: the game's own registries are the same objects in every world, with other tags. Only of what recipes are
     * made of: Diagonal Windows, for one, goes on changing its block tags while the game runs.
     */
    private val tags: Map<ResourceKey<*>, Map<Any, Int>> =
        registries.registries().collect(Collectors.toList()).filter { it.key() in OF_RECIPES }.associate { it.key() to tagsOf(it.value()) }

    /** Which of these recipes are the same in [others], of a world loaded ahead. Mods may add more once it is open. */
    fun sameRecipes(others: Collection<Any>, theirs: RegistryAccess): Set<Any> {
        val byId = others.map { it as AnyRecipe }.associateBy { recipeId(it) }
        return recipes.entries.parallelStream()
            .filter { (id, recipe) -> byId[id].let { it != null && sameBytes(recipe, registries, it, theirs) } }
            .map { it.key }.collect(Collectors.toSet())
    }

    fun without(some: Set<Any>): Collection<Any> = recipes.keys - some

    /** After [difference]: the few recipes that are not the same although the worlds are. */
    var exceptions: Collection<Any> = emptyList()
        private set

    /**
     * Null when they are the same, otherwise what differs. The registries first: the recipes of both need [moveOn].
     * [known]: recipes that are not compared any more, see [sameRecipes]. One recipe in a thousand may differ: Just Enough
     * Breeding loses one now and then while the data loads, and that is no reason to make a player wait for seconds.
     */
    fun difference(now: WorldContents, known: Set<Any>, moveOn: () -> Unit): String? {
        registryDifference(now)?.let { return "$it of the registries" }
        tagDifference(now)?.let { return "the tags of $it" }
        val alike = NumberedRecipes.alike(numbered, now.numbered)
        val gone = (recipes.keys - now.recipes.keys).filter { NumberedRecipes.modOf(it) !in alike }
        val new = (now.recipes.keys - recipes.keys).filter { NumberedRecipes.modOf(it) !in alike }
        val few = recipes.size / 1000
        if (gone.size + new.size > few) {
            return "the list of recipes: ${gone.size} are gone, like ${gone.take(3)}, ${new.size} new, like ${new.take(3)}"
        }
        moveOn()
        val changed = recipes.entries.parallelStream()
            .filter { (id, recipe) ->
                val other = now.recipes[id]
                other != null && id !in known && NumberedRecipes.modOf(id) !in alike && !sameBytes(recipe, now.registries, other, now.registries)
            }
            .map { it.key }.collect(Collectors.toList())
        exceptions = gone + new + changed
        return if (exceptions.size <= few) null else "${changed.size} recipes, like ${changed.take(3)}"
    }

    private fun tagDifference(now: WorldContents): String? {
        for ((key, before) in tags) {
            val after = now.tags[key] ?: continue
            if (after == before) continue
            val changed = (before.keys + after.keys).filter { before[it] != after[it] }
            val (gone, rest) = changed.partition { it !in after }
            val (new, other) = rest.partition { it !in before }
            return "$key: ${gone.size} are gone, ${new.size} new, ${other.size} have other contents, like ${changed.take(3)}"
        }
        return null
    }

    private fun registryDifference(now: WorldContents): String? {
        val pairs = registries.registries().collect(Collectors.toList()).filter { it.key() !in OF_THE_WORLD }.mapNotNull { e ->
            now.registries.registryOrNull(e.key())?.takeIf { it !== e.value() }?.let { Triple(e.key(), e.value(), it) }
        }
        val names = pairs.mapNotNull { (key, a, b) ->
            if (a.keySet() == b.keySet()) null else "$key (${((a.keySet() - b.keySet()) + (b.keySet() - a.keySet())).take(3)} in only one)"
        }
        if (names.isNotEmpty()) return names.joinToString()
        //? if >=1.20.5 {
        val synced = net.minecraft.resources.RegistryDataLoader.SYNCHRONIZED_REGISTRIES
        val different = synced.parallelStream().map { data ->
            val pair = pairs.firstOrNull { it.first == data.key() }
            val values = if (pair == null) emptyList() else otherValues(data, pair.second, pair.third, now.registries)
            if (values.isEmpty()) "" else "${data.key()} (${values.size}, like ${values.first().take(600)})"
        }.filter { it.isNotEmpty() }.collect(Collectors.toList())
        return different.joinToString().ifEmpty { null }
        //?} else
        //return null
    }

    //? if >=1.20.5 {
    @Suppress("UNCHECKED_CAST")
    private fun otherValues(data: net.minecraft.resources.RegistryDataLoader.RegistryData<*>, a: Registry<*>, b: Registry<*>, now: RegistryAccess): List<String> {
        val codec = data.elementCodec() as com.mojang.serialization.Codec<Any>
        val before = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, registries)
        val after = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, now)
        val others = b.references().associateBy { it.key() }
        return a.references().mapNotNull { r ->
            val was = codec.encodeStart(before, r.value())
            val becomes = others[r.key()]?.let { codec.encodeStart(after, it.value()) }
            if (becomes != null && was.result() == becomes.result()) null else "${r.key()}: $was -> $becomes"
        }
    }
    //?}

    companion object {
        private val OF_RECIPES: Set<ResourceKey<*>> by lazy {
            setOf(net.minecraft.core.registries.Registries.ITEM, net.minecraft.core.registries.Registries.FLUID)
        }

        /** Nothing that an item or a recipe is made of. */
        private val OF_THE_WORLD: Set<ResourceKey<*>> by lazy {
            setOf(net.minecraft.core.registries.Registries.DIMENSION_TYPE, net.minecraft.core.registries.Registries.BIOME)
        }

        private fun tagsOf(registry: Registry<*>): Map<Any, Int> {
            val tags = HashMap<Any, Int>()
            for (r in registry.references()) {
                val entry = r.key().hashCode() * 31 + 7
                r.tags().forEach { tags.merge(it, entry, Int::plus) }
            }
            return tags
        }

        private fun recipeId(r: AnyRecipe): Any =
            //? if >=1.20.5 {
            r.id()
            //?} else
            //r.id

        /**
         * Written the way the server sends them. [a] has come from a server, and [b] perhaps not: once it has been sent
         * and read again, a recipe of the Aether is written in another way than before.
         */
        private fun sameBytes(a: AnyRecipe, ofA: RegistryAccess, b: AnyRecipe, ofB: RegistryAccess): Boolean {
            if (a === b) return true
            return try {
                val known = write(a, ofA)
                val sent = write(b, ofB)
                same(known, sent) || same(known, write(read(sent, ofB), ofB))
            } catch (_: Exception) {
                false
            }
        }

        private fun read(sent: ByteBuf, registries: RegistryAccess): AnyRecipe =
            //? if >=1.20.5 {
            RecipeHolder.STREAM_CODEC.decode(net.minecraft.network.RegistryFriendlyByteBuf.decorator(registries).apply(sent))
            //?} else
            //net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket.fromNetwork(net.minecraft.network.FriendlyByteBuf(sent))

        private fun write(r: AnyRecipe, registries: RegistryAccess): ByteBuf {
            val out = Unpooled.buffer(256)
            //? if >=1.20.5 {
            RecipeHolder.STREAM_CODEC.encode(net.minecraft.network.RegistryFriendlyByteBuf.decorator(registries).apply(out), r)
            //?} else
            //net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket.toNetwork(net.minecraft.network.FriendlyByteBuf(out), r)
            return out
        }

        /** Sets and maps inside items have no fixed order: the same bytes in another order are the same recipe. */
        internal fun same(a: ByteBuf, b: ByteBuf): Boolean {
            if (a.readableBytes() != b.readableBytes()) return false
            if (a == b) return true
            val count = IntArray(256)
            for (i in 0 until a.readableBytes()) {
                count[a.getByte(a.readerIndex() + i).toInt() and 0xFF]++
                count[b.getByte(b.readerIndex() + i).toInt() and 0xFF]--
            }
            return count.all { it == 0 }
        }
    }
}
