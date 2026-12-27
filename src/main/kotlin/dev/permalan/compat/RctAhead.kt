// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import java.util.function.Consumer
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.ResourceManager

/**
 * Radical Cobblemon Trainers reads all its trainers (1,700 in Cobbleverse) when a world opens, and everybody waits for
 * the new host meanwhile. The next host reads them ahead, from the very data the world will open with; registering
 * them is left to the mod. See `RctTrainersMixin`.
 */
object RctAhead {
    private const val MOD = "com.gitlab.srcmc.rctmod.api"
    private const val CONTEXT = "mobs"

    private class Prepared(val resources: Any, val trainers: HashMap<String, Any>)

    @Volatile
    private var prepared: Prepared? = null

    /** What the mod may take while it loads its trainers, on the thread that does so. */
    @Volatile
    private var using: Pair<Thread, HashMap<String, Any>>? = null

    /** After the data of the next world has been loaded. Any thread. */
    fun prepare() {
        val mod = try {
            Class.forName("$MOD.RCTMod")
        } catch (_: ClassNotFoundException) {
            return
        }
        try {
            val t = System.nanoTime()
            val used = mod.getMethod("getTrainerManager").invoke(mod.getMethod("getInstance").invoke(null))
            val resources = used.javaClass.getDeclaredField("resourceManager").apply { isAccessible = true }.get(used) ?: return
            val packs = Class.forName("$MOD.data.pack.DataPackManager")
            val data = Class.forName("$MOD.data.pack.TrainerMobData")
            val load = packs.getMethod("loadResource", String::class.java, String::class.java, Consumer::class.java, Class::class.java)
            // One of our own, so that nothing the player's game uses is touched.
            val own = packs.getConstructor(PackType::class.java).newInstance(PackType.SERVER_DATA)
            packs.getMethod("init", ResourceManager::class.java).invoke(own, resources)
            val trainers = HashMap<String, Any>()
            packs.getMethod("listTrainerTeams", PackResources.ResourceOutput::class.java).invoke(own, PackResources.ResourceOutput { file, _ ->
                val id = file.path.substringAfterLast('/').substringBeforeLast('.')
                load.invoke(own, id, CONTEXT, Consumer<Any> { trainers[id] = it }, data)
            })
            packs.getMethod("close").invoke(own)
            prepared = Prepared(resources, trainers)
            PermaLan.LOG.info("Replica: {} trainers read ahead in {} ms", trainers.size, (System.nanoTime() - t) / 1_000_000)
        } catch (e: Throwable) {
            PermaLan.LOG.info("Replica: the trainers are read when the world opens: {}", (e.cause ?: e).toString())
        }
    }

    fun forget() {
        prepared = null
    }

    @JvmStatic
    fun begin(resources: Any?) {
        val ready = prepared ?: return
        prepared = null
        if (ready.resources === resources) using = Thread.currentThread() to ready.trainers
    }

    @JvmStatic
    fun end() {
        using = null
    }

    /** Each one only once: the mod goes on changing it. */
    @JvmStatic
    fun take(trainer: String, context: String): Any? {
        val (thread, trainers) = using ?: return null
        return if (context == CONTEXT && thread === Thread.currentThread()) trainers.remove(trainer) else null
    }
}
