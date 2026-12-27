// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.permalan.PermaLan

/**
 * Says in the log which mod kept the game from drawing on the way to the next host. A mod that does seconds of work in
 * one piece when it gets a new world can't be seen from the outside otherwise.
 */
object StillWatch {
    private const val LOOK_MILLIS = 50L
    private const val STILL_MILLIS = 700L
    private val PLAIN = arrayOf(
        "java.", "jdk.", "sun.", "com.sun.", "kotlin.", "net.minecraft.", "com.mojang.", "net.fabricmc.", "net.neoforged.",
        "net.minecraftforge.", "cpw.mods.", "org.lwjgl.", "org.joml.", "it.unimi.", "io.netty.", "com.google.", "org.apache.",
        "org.slf4j.", "org.spongepowered.", "com.llamalad7.", "dev.permalan.",
    )

    private val JAVA = arrayOf("java.", "jdk.", "sun.", "com.sun.", "kotlin.")

    /** What a mixin adds to a class of the game: its mod is in the name. */
    private val ADDED = Regex("""^[a-zA-Z]+\$[a-z0-9]+\$([a-z0-9_-]+)\$.*""")

    private val DRAWING = net.minecraft.client.renderer.GameRenderer::class.java.name

    @Volatile private var frames = 0
    private var watching: Thread? = null

    /** Client thread, every frame. */
    @JvmStatic
    fun frame() {
        frames++
        if (!Curtain.isSettling || watching?.isAlive == true) return
        val game = Thread.currentThread()
        watching = Thread({ watch(game) }, "PermaLAN-StillWatch").apply { isDaemon = true; start() }
    }

    private fun watch(game: Thread) {
        var seen = frames
        var since = System.nanoTime()
        val who = HashMap<String, Int>()
        val where = HashMap<String, Int>()
        val all = HashMap<String, Int>()
        val first = frames
        var told = false
        while (Curtain.isSettling && game.isAlive) {
            Thread.sleep(LOOK_MILLIS)
            if (Curtain.isUp) {
                all.merge(doing(game.stackTrace), 1, Int::plus)
            } else if (!told && all.isNotEmpty()) {
                told = true
                PermaLan.LOG.info("Handoff: {} frames while the picture was up, the time went to {}", frames - first, most(all, 6))
            }
            if (frames == seen) {
                val stack = game.stackTrace
                who.merge(blame(stack), 1, Int::plus)
                where.merge(place(stack), 1, Int::plus)
                continue
            }
            val millis = (System.nanoTime() - since) / 1_000_000
            if (millis > STILL_MILLIS) {
                // Far fewer looks than one each 50 ms: the whole program stood still, for instance to tidy up memory.
                PermaLan.LOG.info("Handoff: nothing was drawn for {} ms, {} looks: {}; in {}", millis, who.values.sum(), most(who, 3), most(where, 4))
            }
            seen = frames
            since = System.nanoTime()
            who.clear()
            where.clear()
        }
    }

    private fun most(who: Map<String, Int>, count: Int): String {
        val looks = who.values.sum()
        return who.entries.sortedByDescending { it.value }.take(count).joinToString { "${it.key} ${it.value * 100 / looks} %" }
    }

    /** Drawing the world is slow on its own on a weak graphics card, whichever mod is in it. */
    private fun doing(stack: Array<StackTraceElement>): String =
        if (stack.any { it.className == DRAWING }) "drawing" else blame(stack)

    /** The innermost method that is not Java's own, and which part of PermaLAN it was called from, if any. */
    internal fun place(stack: Array<StackTraceElement>): String {
        val inner = stack.firstOrNull { e -> JAVA.none { e.className.startsWith(it) } } ?: return "Java"
        val ours = stack.firstOrNull { it.className.startsWith("dev.permalan.") || it.className.startsWith("dev.hopline.") }
        return if (ours == null || ours === inner) name(inner) else "${name(inner)} from ${name(ours)}"
    }

    private fun name(e: StackTraceElement) = e.className.substringBefore("$$").substringAfterLast('.') + "." + e.methodName

    internal fun blame(stack: Array<StackTraceElement>): String {
        for (e in stack) {
            if (PLAIN.none { e.className.startsWith(it) }) return e.className.substringBefore("$$")
            ADDED.find(e.methodName)?.let { if (it.groupValues[1] != "permalan") return "mod " + it.groupValues[1] }
        }
        return "the game"
    }
}
