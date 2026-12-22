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

    /** Read now: the game's own registries are the same objects in every world, with other tags. */
    private val tags: Map<ResourceKey<*>, Map<Any, Int>> =
        registries.registries().collect(Collectors.toList()).associate { it.key() to tagsOf(it.value()) }

    /** Which of these recipes are the same in [others], of a world loaded ahead. Mods may add more once it is open. */
    fun sameRecipes(others: Collection<Any>, theirs: RegistryAccess): Set<Any> {
        val byId = others.map { it as AnyRecipe }.associateBy { recipeId(it) }
        return recipes.entries.parallelStream()
            .filter { (id, recipe) -> byId[id].let { it != null && sameBytes(recipe, registries, it, theirs) } }
            .map { it.key }.collect(Collectors.toSet())
    }

    /**
     * Null when they are the same, otherwise what differs. The registries first: the recipes of both need [moveOn].
     * [known]: recipes that are not compared any more, see [sameRecipes].
     */
    fun difference(now: WorldContents, known: Set<Any>, moveOn: () -> Unit): String? {
        registryDifference(now)?.let { return "$it of the registries" }
        tagDifference(now)?.let { return "the tags of $it" }
        if (recipes.keys != now.recipes.keys) return "the list of recipes"
        moveOn()
        val different = recipes.entries.parallelStream()
            .filter { (id, recipe) -> id !in known && !sameBytes(recipe, now.registries, now.recipes.getValue(id), now.registries) }
            .findAny()
        return different.map { "the recipe ${it.key}" }.orElse(null)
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
        val pairs = registries.registries().collect(Collectors.toList()).mapNotNull { e ->
            now.registries.registryOrNull(e.key())?.takeIf { it !== e.value() }?.let { Triple(e.key(), e.value(), it) }
        }
        for ((key, a, b) in pairs) {
            if (a.keySet() != b.keySet()) return key.toString()
        }
        //? if >=1.20.5 {
        val synced = net.minecraft.resources.RegistryDataLoader.SYNCHRONIZED_REGISTRIES
        val different = synced.parallelStream().filter { data ->
            val pair = pairs.firstOrNull { it.first == data.key() } ?: return@filter false
            !sameValues(data, pair.second, pair.third, now.registries)
        }.findAny()
        return different.map { it.key().toString() }.orElse(null)
        //?} else
        //return null
    }

    //? if >=1.20.5 {
    @Suppress("UNCHECKED_CAST")
    private fun sameValues(data: net.minecraft.resources.RegistryDataLoader.RegistryData<*>, a: Registry<*>, b: Registry<*>, now: RegistryAccess): Boolean {
        val codec = data.elementCodec() as com.mojang.serialization.Codec<Any>
        val before = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, registries)
        val after = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, now)
        val others = b.references().associateBy { it.key() }
        return a.references().all { r ->
            val other = others[r.key()] ?: return false
            codec.encodeStart(before, r.value()).result() == codec.encodeStart(after, other.value()).result()
        }
    }
    //?}

    companion object {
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

        /** Written the way the server sends them. */
        private fun sameBytes(a: AnyRecipe, ofA: RegistryAccess, b: AnyRecipe, ofB: RegistryAccess): Boolean {
            if (a === b) return true
            return try {
                same(write(a, ofA), write(b, ofB))
            } catch (_: Exception) {
                false
            }
        }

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
