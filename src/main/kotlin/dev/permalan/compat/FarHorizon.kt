// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import dev.permalan.PermaLan
import dev.permalan.handoff.Seamless
import net.minecraft.client.Minecraft
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * When Distant Horizons goes from one world to the next, it gives its threads five seconds to finish. Some of them wait
 * for the game's thread to take over what they have made, and that does not happen meanwhile: it is the one that
 * waits, or has nothing of theirs to draw. So nobody gets on until the time is over. Here the game's thread does its part.
 *
 * Before that it waits just as long for the old host to answer what it has asked for.
 */
object FarHorizon {
    private const val LOOK_MILLIS = 5L
    private const val ANSWER_MILLIS = 100L

    private val changesHost get() = Seamless.isOn || Seamless.changing

    /** How many threads other than the game's are waiting. */
    private val waiting = java.util.concurrent.atomic.AtomicInteger()

    /** It looks at the same threads in between, for a moment. */
    private val asks = ThreadLocal.withInitial { false }

    private val part: (() -> Unit)? by lazy {
        try {
            val type = Class.forName("com.seibel.distanthorizons.core.render.RenderThreadTaskHandler")
            val handler = type.getField("INSTANCE").get(null)
            val work = type.getMethod("runRenderThreadTasks")
            ({
                try {
                    work.invoke(handler)
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    PermaLan.LOG.warn("Distant Horizons: {}", e.cause.toString())
                }
            })
        } catch (e: ReflectiveOperationException) {
            PermaLan.LOG.warn("Distant Horizons may need some seconds to change worlds: {}", e.toString())
            null
        }
    }

    /** Whether [threads] have ended in time, or null if it is not a change of host. */
    @JvmStatic
    fun ended(threads: ExecutorService, time: Long, unit: TimeUnit): Boolean? {
        if (!changesHost || asks.get()) return null
        val part = part ?: return null
        val own = Minecraft.getInstance().isSameThread
        val until = System.nanoTime() + unit.toNanos(time)
        if (!own) waiting.incrementAndGet()
        asks.set(true)
        try {
            while (!threads.isTerminated && System.nanoTime() < until) {
                if (own) part()
                threads.awaitTermination(LOOK_MILLIS, TimeUnit.MILLISECONDS)
            }
        } finally {
            asks.remove()
            if (!own) waiting.decrementAndGet()
        }
        return threads.isTerminated
    }

    /** [closing] goes on by itself, as it also does after the five seconds. */
    @JvmStatic
    fun unanswered(closing: CompletableFuture<Void>?) {
        if (changesHost) closing?.completeOnTimeout(null, ANSWER_MILLIS, TimeUnit.MILLISECONDS)
    }

    /** Client thread, in every frame between two hosts. */
    fun frame() {
        if (waiting.get() > 0) part?.invoke()
    }
}
