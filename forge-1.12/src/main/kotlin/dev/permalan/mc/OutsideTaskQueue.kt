// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import dev.permalan.PermaLan
import net.minecraft.client.Minecraft

/**
 * 1.12.2 keeps its queue of scheduled tasks locked while it runs them, and `addScheduledTask` needs that lock. Opening
 * or leaving a world waits for the server thread, so doing it from a task hangs the game for good as soon as a mod
 * schedules something from the server thread meanwhile (Thermal Expansion does, on every world load).
 */
object OutsideTaskQueue {
    private val waiting = ArrayDeque<Runnable>()

    /** Runs [action] now or, inside a scheduled task, at the end of the next tick. Client thread only. */
    @JvmStatic
    fun run(action: Runnable) {
        if ((Minecraft.getMinecraft() as TaskQueueOwner).`permalan$holdsTaskQueue`()) waiting.addLast(action) else action.run()
    }

    @JvmStatic
    fun tick() {
        while (true) {
            val action = waiting.removeFirstOrNull() ?: return
            // As the game does with its own tasks: one that fails is logged and does not close the game
            try {
                action.run()
            } catch (e: Exception) {
                PermaLan.LOG.error("A delayed client action failed", e)
            }
        }
    }
}
