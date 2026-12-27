// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import java.util.IdentityHashMap
import net.minecraft.core.Holder
import net.minecraft.core.Registry
import net.minecraft.core.RegistryAccess
import net.minecraft.resources.ResourceKey

/**
 * Every connection has registries of its own (enchantments, paintings, what mods add), even when their contents are
 * the same. Items made with the old ones cannot be sent or saved with the new ones. Here the old entries, which nobody
 * else uses any more, turn into the new ones.
 */
object OldRegistries {
    /** What a mixin adds to every [Holder.Reference]. */
    interface Reference {
        fun `permalan$owner`(): Any?
        fun `permalan$become`(other: Any)
    }

    /** Since the last time nothing was kept, one for every world left. */
    private val old = ArrayList<RegistryAccess>()

    /** The owners of all of [old] and of the current one, to the current one. Never changed, only replaced. */
    @Volatile
    private var current: Map<Any, Any> = emptyMap()

    /** Everything kept from [before] goes on in [now], which has the same contents. */
    fun moveOn(before: RegistryAccess, now: RegistryAccess) {
        if (before === now) return
        if (old.none { it === before }) old.add(before)
        val owners = IdentityHashMap<Any, Any>(current)
        for (access in old) {
            access.registries().forEach { entry ->
                val target = now.registryOrNull(entry.key())
                if (target != null && target !== entry.value()) moveOn(entry.value(), target, owners)
            }
        }
        val latest = owners.values.filterTo(java.util.Collections.newSetFromMap(IdentityHashMap())) { it !in owners.keys }
        // Older ones point to the one that has just been left: follow them to the end.
        for (key in owners.keys.toList()) {
            var to = owners.getValue(key)
            while (to !in latest) to = owners[to] ?: break
            owners[key] = to
        }
        current = owners
    }

    @Suppress("UNCHECKED_CAST")
    private fun moveOn(from: Registry<*>, to: Registry<*>, owners: MutableMap<Any, Any>) {
        for (r in from.references()) {
            val n = (to as Registry<Any>).reference(r.key() as ResourceKey<Any>) ?: continue
            if (n === r) continue
            val stale = r as Any as Reference
            val was = stale.`permalan$owner`()
            val becomes = (n as Any as Reference).`permalan$owner`()
            if (was != null && becomes != null && was !== becomes) owners[was] = becomes
            stale.`permalan$become`(n)
        }
    }

    /** Whether both are the registry in use, one of them under an old name. */
    fun same(a: Any?, b: Any?): Boolean {
        val c = current
        if (c.isEmpty() || a == null || b == null) return false
        return (c[a] ?: a) === (c[b] ?: b)
    }

    fun forget() {
        old.clear()
        current = emptyMap()
    }

    fun RegistryAccess.registryOrNull(key: ResourceKey<out Registry<*>>): Registry<*>? =
        registries().filter { it.key() == key }.findFirst().orElse(null)?.value()

    fun Registry<*>.references(): List<Holder.Reference<*>> =
        //? if >=1.21.2 {
        /*listElements().map { it as Holder.Reference<*> }.toList()
        *///?} else
        holders().map { it as Holder.Reference<*> }.toList()

    fun <T : Any> Registry<T>.reference(key: ResourceKey<T>): Holder.Reference<T>? =
        //? if >=1.21.2 {
        /*get(key).orElse(null)
        *///?} else
        getHolder(key).orElse(null)
}
