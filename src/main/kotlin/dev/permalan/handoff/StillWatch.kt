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

    /** What a mixin adds to a class of the game: its mod is in the name. */
    private val ADDED = Regex("""^[a-zA-Z]+\$[a-z0-9]+\$([a-z0-9_-]+)\$.*""")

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
        while (Curtain.isSettling && game.isAlive) {
            Thread.sleep(LOOK_MILLIS)
            if (frames == seen) {
                who.merge(blame(game.stackTrace), 1, Int::plus)
                continue
            }
            val millis = (System.nanoTime() - since) / 1_000_000
            if (millis > STILL_MILLIS) {
                val looks = who.values.sum()
                val most = who.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key} ${it.value * 100 / looks} %" }
                PermaLan.LOG.info("Handoff: nothing was drawn for {} ms: {}", millis, most)
            }
            seen = frames
            since = System.nanoTime()
            who.clear()
        }
    }

    internal fun blame(stack: Array<StackTraceElement>): String {
        for (e in stack) {
            if (PLAIN.none { e.className.startsWith(it) }) return e.className.substringBefore("$$")
            ADDED.find(e.methodName)?.let { if (it.groupValues[1] != "permalan") return "mod " + it.groupValues[1] }
        }
        return "the game"
    }
}
