// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.hopline.compat.currentScreen
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen

/**
 * JEI builds its lists again on every join, on the thread of the game: in All the Mods 11 that is most of the time it
 * takes to go on with the next host. The world is the same one, so JEI is not stopped on the way, and goes on when the
 * new host turns out to have exactly the same recipes, tags and registries. Otherwise it starts again as usual.
 */
object KeptJei {
    private const val STARTER = "mezz.jei.library.startup.JeiStarter"
    private const val FORGET_MILLIS = 180_000L

    /**
     * On Fabric two equal enchantments of two connections are different for the game since they come with the world,
     * so JEI would no longer find an enchanted book. NeoForge compares them by name.
     */
    private val supported: Boolean by lazy {
        //? if fabric && >=1.20.5 {
        false
        //?} else
        //runCatching { Class.forName(STARTER, false, javaClass.classLoader) }.isSuccess
    }

    /** What JEI was built from. Mods go on adding tags once the world is open, so not what there is at the end. */
    @Volatile
    private var seen: WorldContents? = null

    /** What there was when JEI began to start: its plugins may add recipes of their own while it does. */
    private var starting: WorldContents? = null

    private class Compared(val seen: WorldContents, val same: Set<Any>)

    /** Recipes that are the same in the world this player opens next. */
    @Volatile
    private var compared: Compared? = null

    /** On the way from one host to the next, since then. */
    private var moving = false
    private var leftAt = 0L

    /** JEI's own object that starts and stops it, while it should be stopped and is not. */
    private var starter: Any? = null
    private var stopping = false

    /** Any thread, while everybody still plays: the slow part of the comparison, with the world loaded to host it here. */
    fun compareAhead(next: net.minecraft.server.WorldStem) {
        val now = seen ?: return
        try {
            val t0 = System.nanoTime()
            val same = now.sameRecipes(next.dataPackResources().recipeManager.recipes, next.registries().compositeAccess())
            compared = Compared(now, same)
            PermaLan.LOG.info("JEI: {} of {} recipes are the same in the next world ({} ms), not like {}", same.size, now.recipeCount, (System.nanoTime() - t0) / 1_000_000, now.without(same).take(4))
        } catch (t: Throwable) {
            PermaLan.LOG.warn("JEI: recipes not compared ahead: {}", t.toString())
        }
    }

    /** Client thread, still in the world of the last host. */
    fun leaving() {
        moving = supported && seen != null
        leftAt = System.nanoTime()
    }

    /** JEI is about to stop. True to go on. */
    fun keep(jei: Any): Boolean {
        if (stopping) return false
        if (!moving) {
            seen = null
            OldRegistries.forget()
            return false
        }
        starter = jei
        return true
    }

    /** JEI is about to start. True when it does not need to. */
    fun reuse(): Boolean {
        val arrived = moving
        moving = false
        val before = seen
        starting = null
        if (starter == null || before == null || !arrived) {
            if (supported) starting = readOrNull()
            return false
        }
        val t0 = System.nanoTime()
        val difference = try {
            val now = read(Minecraft.getInstance()) ?: throw IllegalStateException("not in a world")
            starting = now
            val known = compared?.takeIf { it.seen === before && Minecraft.getInstance().hasSingleplayerServer() }?.same ?: emptySet()
            before.difference(now, known) { OldRegistries.moveOn(before.registries, now.registries) }
                .also { if (it == null) goOn(now) }
        } catch (t: Throwable) {
            t.toString()
        }
        val millis = (System.nanoTime() - t0) / 1_000_000
        if (difference == null) {
            starter = null
            starting = null
            PermaLan.LOG.info("JEI: goes on as it was, the next host has the same {} recipes ({} ms), except {}", seen?.recipeCount, millis, before.exceptions)
            return true
        }
        PermaLan.LOG.info("JEI: starts again, the next host does not have the same: {} ({} ms)", difference, millis)
        stop()
        return false
    }

    /** JEI has started. */
    fun started() {
        if (!supported) return
        seen = starting
        starting = null
    }

    private fun readOrNull(): WorldContents? = try {
        read(Minecraft.getInstance())
    } catch (t: Throwable) {
        PermaLan.LOG.warn("JEI: it will start again with the next host: {}", t.toString())
        null
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        if (!moving) return
        val gone = mc.level == null && mc.currentScreen is TitleScreen
        if (!gone && System.nanoTime() - leftAt < FORGET_MILLIS * 1_000_000) return
        moving = false
        stop()
    }

    private fun stop() {
        seen = null
        compared = null
        OldRegistries.forget()
        val jei = starter ?: return
        starter = null
        stopping = true
        try {
            jei.javaClass.getMethod("stop").invoke(jei)
        } catch (t: Throwable) {
            PermaLan.LOG.warn("JEI: could not stop it", t)
        } finally {
            stopping = false
        }
    }

    private fun read(mc: Minecraft): WorldContents? {
        val level = mc.level ?: return null
        //? if >=1.21.2 {
        /*val recipes = Class.forName("mezz.jei.common.Internal").getMethod("getClientSyncedRecipes").invoke(null)
            as net.minecraft.world.item.crafting.RecipeMap
        return WorldContents(level.registryAccess(), recipes.values())
        *///?} else
        return WorldContents(level.registryAccess(), level.recipeManager.recipes)
    }

    private fun goOn(now: WorldContents) {
        seen = now
        // For what JEI writes to its settings: bookmarks, hidden items.
        try {
            Class.forName("mezz.jei.common.util.RegistryUtil")
                .getMethod("setRegistryAccess", net.minecraft.core.RegistryAccess::class.java).invoke(null, now.registries)
        } catch (_: ReflectiveOperationException) {
            // Versions that ask the level every time.
        }
    }
}
