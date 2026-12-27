// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import net.minecraft.server.MinecraftServer
//? if neoforge {
/*import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.ModList
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent
*///?}
//? if forge {
/*import net.minecraftforge.event.server.ServerAboutToStartEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.ModList
*///?}

/**
 * What the loader and some mods change in the world generation when a server is about to open its levels: the ores and
 * trees of other mods, whole biomes, the rules of the surface, houses in villages. The next host's copy is a server
 * that is never started. Without this its new land came out as another one, and only what the host still had the time
 * to put right was the same in the end.
 *
 * Only this part of the start: what else mods do then is for a world that somebody plays in.
 */
object WorldgenAtStart {
    private const val LITHOSTITCHED = "dev.worldgen.lithostitched"
    private const val BLUEPRINT = "com.teamabnormals.blueprint.common.world.modification"
    private const val BIOLITH = "com.terraformersmc.biolith.impl.biome.BiomeCoordinator"

    /** The copy that has changed what some mods keep once for the whole game. */
    private var changedBy: MinecraftServer? = null

    /** On the thread of [server]: right before it creates its levels, which is what [create] does. */
    fun with(server: MinecraftServer, create: () -> Unit) {
        synchronized(this) { changedBy = server }
        try {
            run(server)
            create()
        } catch (t: Throwable) {
            ended(server)
            throw t
        }
    }

    private fun run(server: MinecraftServer) {
        //? if forge || neoforge {
        /*events(server)
        *///?}
        // From here on they do not wait for the event of the loader, so it is the same on all of them.
        if (!call("$LITHOSTITCHED.impl.LithostitchedInternalHooks", "onServerAboutToStart", server)) {
            call("$LITHOSTITCHED.worldgen.modifier.Modifier", "applyModifiers", server)
            call("$LITHOSTITCHED.worldgen.surface.SurfaceRuleManager", "applySurfaceRules", server)
        }
        call("$BLUEPRINT.ModdedBiomeSlicesManager", "onServerAboutToStart", server)
        call(BIOLITH, "handleServerStarting", server)
    }

    /** The levels of [server] are closed. What is kept once for the whole game must not stay for the next world. */
    fun ended(server: MinecraftServer) {
        synchronized(this) {
            if (changedBy !== server) return
            changedBy = null
            call(BIOLITH, "handleServerStopped", server)
        }
    }

    /**
     * A world that somebody plays in is about to start, and a copy nobody needs any more may still be closing: that must
     * not take from this world later what its mods set up now.
     */
    fun beforeWorld() {
        synchronized(this) { changedBy }?.let(::ended)
    }

    //? if forge || neoforge {
    /*private fun events(server: MinecraftServer) {
        for (loader in listOf("net.neoforged.neoforge", "net.minecraftforge")) call("$loader.server.ServerLifecycleHooks", "runModifiers", server)
        val event = ServerAboutToStartEvent(server)
        for (m in listeners) attempt(m) { it.invoke(null, event) }
        call("com.github.alexthe666.citadel.server.generation.VillageHouseManager", "addAllHouses", server.registryAccess())
    }

    /^* Of all that listen to the start of a server, those that have to do with the world generation. ^/
    private val listeners: List<Method> by lazy {
        val event = ServerAboutToStartEvent::class.java
        val found = LinkedHashSet<Method>()
        find("terrablender.handler.InitializationHandler", "onServerAboutToStart", event)?.let(found::add)
        try {
            val argument = "(L${event.name.replace('.', '/')};)V"
            for (scan in ModList.get().allScanData) for (a in scan.annotations) {
                if (a.annotationType().className != SubscribeEvent::class.java.name || !a.memberName().endsWith(argument)) continue
                val owner = a.clazz().className
                if (concerns(owner)) find(owner, a.memberName().substringBefore('('), event)?.let(found::add)
            }
        } catch (e: Throwable) {
            PermaLan.LOG.warn("Replica: cannot find out which mods change the world generation: {}", e.toString())
        }
        if (found.isNotEmpty()) PermaLan.LOG.info("Replica: the copy gets the world generation of {}", found.map { it.declaringClass.name })
        found.toList()
    }
    *///?}

    private val ABOUT_LAND = Regex("village|structure|biome|jigsaw|worldgen|world\\.gen|levelgen|terrain|generation|terrablender|blueprint")

    /** By the name of the class: there is nothing else to tell by what it is for. */
    internal fun concerns(owner: String): Boolean = ABOUT_LAND.containsMatchIn(owner.lowercase())

    private fun find(owner: String, name: String, vararg arguments: Class<*>): Method? = try {
        Class.forName(owner).declaredMethods.firstOrNull { m ->
            m.name == name && Modifier.isStatic(m.modifiers) && m.parameterCount == arguments.size &&
                m.parameterTypes.indices.all { m.parameterTypes[it].isAssignableFrom(arguments[it]) }
        }?.apply { isAccessible = true }
    } catch (_: ClassNotFoundException) {
        null
    } catch (e: Throwable) {
        PermaLan.LOG.warn("Replica: {} cannot be asked about the world generation: {}", owner, e.toString())
        null
    }

    /** False when there is no such mod, or it does this in another way. */
    private fun call(owner: String, name: String, argument: Any): Boolean {
        val method = find(owner, name, argument.javaClass) ?: return false
        attempt(method) { it.invoke(null, argument) }
        return true
    }

    /** The comparison with the host corrects what is missing then. */
    private fun attempt(method: Method, action: (Method) -> Unit) {
        try {
            action(method)
        } catch (e: Throwable) {
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            PermaLan.LOG.warn("Replica: the world generation of {} is missing in the copy: {}", method.declaringClass.name, cause.toString())
        }
    }
}
