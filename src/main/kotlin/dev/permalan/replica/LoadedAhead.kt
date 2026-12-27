// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import net.minecraft.server.WorldStem

/**
 * The tags of the game's own registries (blocks, items) as they are right after loading a world's data: with those that
 * mods add at that moment, like the meteors of NeoVitae. On leaving a server NeoForge puts the registries back as they
 * were at startup, without any of them. Loading them again is not possible: some mods can do their part just once.
 */
class LoadedTags(stem: WorldStem) {
    //? if neoforge && >=1.21.2 {
    /*private val tags = (stem.dataPackResources() as dev.permalan.mixin.ServerResourcesTagsAccessor).`permalan$tags`()
        .mapNotNull { stem.registries().compositeAccess().lookup(it.key()).orElse(null) }
        .map { copy(it) }

    private fun <T : Any> copy(registry: net.minecraft.core.Registry<T>): () -> Unit {
        val tags = HashMap<net.minecraft.tags.TagKey<T>, List<net.minecraft.core.Holder<T>>>()
        registry.tags.forEach { named -> tags[named.key()] = named.stream().toList() }
        return { registry.prepareTagReload(net.minecraft.tags.TagLoader.LoadResult(registry.key(), tags)).apply() }
    }
    *///?}

    fun bindAgain() {
        //? if neoforge && >=1.21.2
        //tags.forEach { it() }
    }
}

/** What a mixin adds to the recipes of a server. */
interface PreparedRecipes {
    //? if >=1.21.2
    //fun `permalan$prepare`(flags: net.minecraft.world.flag.FeatureFlagSet)
}

/** What the server of this world would do on the game's thread when it is created. */
fun WorldStem.prepareRecipes() {
    //? if >=1.21.2 {
    /*val flags = data().enabledFeatures()
    (dataPackResources().recipeManager as Any as PreparedRecipes).`permalan$prepare`(flags)
    *///?}
}

internal fun WorldStem.data(): net.minecraft.world.level.storage.WorldData =
    //? if >=26.1 {
    /*worldDataAndGenSettings().data()
    *///?} else
    worldData()
