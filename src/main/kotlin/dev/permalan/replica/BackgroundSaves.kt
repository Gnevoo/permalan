package dev.permalan.replica

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Fast Async World Save writes level.dat and the data of the dimensions on a thread of its own, after the save. */
object BackgroundSaves {
    private val writer: Executor? by lazy {
        runCatching {
            Class.forName("com.fastasyncworldsave.FastAsyncWorldSave").getField("threadPool").get(null) as Executor
        }.getOrNull()
    }

    /** Done when everything that has been saved so far is in the files; null when it already is. */
    fun pending(): CompletableFuture<Void>? = writer?.let { runCatching { CompletableFuture.runAsync({}, it) }.getOrNull() }
}
