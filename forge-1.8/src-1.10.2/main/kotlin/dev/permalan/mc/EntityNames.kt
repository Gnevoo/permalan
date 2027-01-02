// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import net.minecraft.entity.EntityList
import net.minecraft.util.ResourceLocation

/** Creatures have a plain name here ("Zombie"), and the ones of mods carry the mod's in front ("themod.Dragon"). */
fun entityNames(): Set<ResourceLocation> = EntityList.getEntityNameList().mapTo(HashSet()) {
    ResourceLocation(it.substringBefore('.', "minecraft"), it.substringAfter('.'))
}
