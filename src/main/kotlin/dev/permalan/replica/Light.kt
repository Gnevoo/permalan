// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.CompletableFuture
import net.minecraft.server.MinecraftServer

/** Light is computed on a thread of its own. What is saved before it has finished keeps the old light for good. */
object Light {
    /** Done when the light of all the changes made until now is computed. */
    fun settled(server: MinecraftServer): CompletableFuture<*> = CompletableFuture.allOf(
        *server.allLevels.map { settled(it.chunkSource.lightEngine) }.toTypedArray(),
    )

    /** Server thread: waits for it, at most [millis], and marks the chunks whose light has changed. */
    fun settle(server: MinecraftServer, millis: Long = Long.MAX_VALUE / 2_000_000) {
        val until = System.nanoTime() + millis * 1_000_000
        val settled = settled(server)
        server.managedBlock {
            for (l in server.allLevels) l.chunkSource.lightEngine.tryScheduleUpdate()
            settled.isDone || System.nanoTime() - until > 0
        }
        for (l in server.allLevels) while (System.nanoTime() - until < 0 && l.chunkSource.pollTask()) Unit
    }

    private fun settled(engine: net.minecraft.server.level.ThreadedLevelLightEngine): CompletableFuture<*> {
        //? if >=1.20.2 {
        return engine.waitForPendingTasks(0, 0)
        //?} else {
        /*return CompletableFuture.runAsync({}) { BEHIND_ALL.invoke(engine, 0, 0, LAST, it) }.also { engine.tryScheduleUpdate() }
        *///?}
    }

    //? if <1.20.2 {
    /*// What later versions have as waitForPendingTasks. Found by its form: its names differ, and mods like Starlight keep it.
    private val BEHIND_ALL: java.lang.reflect.Method =
        net.minecraft.server.level.ThreadedLevelLightEngine::class.java.declaredMethods.first { m ->
            m.parameterCount == 4 && m.parameterTypes[0] == Int::class.java && m.parameterTypes[1] == Int::class.java &&
                m.parameterTypes[2].isEnum && m.parameterTypes[3] == Runnable::class.java
        }.apply { isAccessible = true }

    // After the light of the same round has spread.
    private val LAST: Any = BEHIND_ALL.parameterTypes[2].enumConstants.last()
    *///?}
}
