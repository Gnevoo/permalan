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
        /*// A marker comes before the light of its own round is spread, so the second one is behind all that was waiting.
        val first = LightMarker()
        engine.setLightEnabled(first, false)
        return first.reached.thenCompose {
            val second = LightMarker()
            engine.setLightEnabled(second, false)
            engine.tryScheduleUpdate()
            second.reached
        }
        *///?}
    }
}
