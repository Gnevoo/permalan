// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import net.minecraft.commands.Commands
import net.minecraft.core.HolderLookup
import net.minecraft.core.Registry
import net.minecraft.core.registries.Registries
import net.minecraft.server.WorldLoader
import net.minecraft.server.WorldStem
import net.minecraft.server.packs.repository.PackRepository
import net.minecraft.server.packs.repository.ServerPacksSource
import net.minecraft.Util
//? if >=1.20.5 {
import net.minecraft.world.level.chunk.status.ChunkStatus
//?} else
//import net.minecraft.world.level.chunk.ChunkStatus
import net.minecraft.world.level.dimension.LevelStem
import net.minecraft.world.level.storage.LevelStorageSource

//? if >=1.21.2 {
/*private typealias Worldgen = HolderLookup.Provider
*///?} else
private typealias Worldgen = net.minecraft.core.RegistryAccess.Frozen

/** What it takes to open a world without the game's loading screen: a server for the shadow, or data loaded ahead. */
class ShadowServer(private val mc: Minecraft, levelId: String) : AutoCloseable {
    val access: LevelStorageSource.LevelStorageAccess = mc.levelSource.createAccess(levelId)
    val packs: PackRepository = ServerPacksSource.createPackRepository(access)

    /** Registries for one server. They cannot be shared: some mods change them once per server and refuse a second time. */
    inner class Loaded(val stem: WorldStem, private val stems: Registry<LevelStem>, private val worldgen: Worldgen) {
        val tags = LoadedTags(stem)

        /** The same data with the world's settings as level.dat has them now. */
        fun refreshed(): WorldStem {
            val data = read(stem.data().dataConfiguration, stems, worldgen).settings
            return WorldStem(stem.resourceManager(), stem.dataPackResources(), stem.registries(), data)
        }
    }

    private class Settings(
        //? if >=26.1 {
        /*val settings: net.minecraft.world.level.storage.LevelDataAndDimensions.WorldDataAndGenSettings,
        *///?} else
        val settings: net.minecraft.world.level.storage.WorldData,
        val dimensions: net.minecraft.core.RegistryAccess.Frozen,
    )

    /** level.dat as it is now. */
    private fun read(packs: net.minecraft.world.level.WorldDataConfiguration, stems: Registry<LevelStem>, worldgen: Worldgen): Settings {
        //? if >=26.1 {
        /*val d = LevelStorageSource.getLevelDataAndDimensions(access, access.getUnfixedDataTag(false), packs, stems, worldgen)
        return Settings(d.worldDataAndGenSettings(), d.dimensions().dimensionsRegistryAccess())
        *///?} else if >=1.20.5 {
        val d = LevelStorageSource.getLevelDataAndDimensions(access.dataTag, packs, stems, worldgen)
        return Settings(d.worldData(), d.dimensions().dimensionsRegistryAccess())
        //?} else {
        /*val ops = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, worldgen)
        val d = access.getDataTag(ops, packs, stems, worldgen.allRegistriesLifecycle()) ?: throw java.io.IOException("level.dat cannot be read")
        return Settings(d.first, d.second.dimensionsRegistryAccess())
        *///?}
    }

    private fun packConfig(): WorldLoader.PackConfig =
        //? if >=26.1 {
        /*LevelStorageSource.getPackConfig(access.getUnfixedDataTag(false), packs, false)
        *///?} else if >=1.20.5 {
        LevelStorageSource.getPackConfig(access.dataTag, packs, false)
        //?} else
        //WorldLoader.PackConfig(packs, access.dataConfiguration ?: throw java.io.IOException("level.dat cannot be read"), false, false)

    /**
     * Blocks this thread, and does on it what Minecraft would do on the render thread, so the game does not stutter.
     * Once [cancelled] nothing more of it runs, as many mods keep in static fields what was loaded last.
     */
    fun load(cancelled: () -> Boolean): Loaded {
        val here = LinkedBlockingQueue<Runnable>()
        val init = WorldLoader.InitConfig(
            packConfig(),
            Commands.CommandSelection.INTEGRATED,
            //? if >=1.21.11 {
            /*net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER,
            *///?} else
            2,
        )
        loading.incrementAndGet()
        try {
            return load(init, here, cancelled)
        } finally {
            loading.decrementAndGet()
        }
    }

    private fun load(init: WorldLoader.InitConfig, here: LinkedBlockingQueue<Runnable>, cancelled: () -> Boolean): Loaded {
        lateinit var stems: Registry<LevelStem>
        lateinit var worldgen: Worldgen
        val future: CompletableFuture<WorldStem> = WorldLoader.load(init, { ctx ->
            //? if >=1.21.2 {
            /*stems = ctx.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM)
            *///?} else
            stems = ctx.datapackDimensions().registryOrThrow(Registries.LEVEL_STEM)
            //? if >=26.3 {
            /*worldgen = ctx.datapackWorldRegistries()
            *///?} else
            worldgen = ctx.datapackWorldgen()
            val d = read(ctx.dataConfiguration(), stems, worldgen)
            WorldLoader.DataLoadOutput(d.settings, d.dimensions)
        }, ::WorldStem, Util.backgroundExecutor(), { here.add(it) })
        while (!future.isDone) {
            if (cancelled()) throw java.util.concurrent.CancellationException("The copy is not needed any more")
            here.poll(20, TimeUnit.MILLISECONDS)?.run()
        }
        return Loaded(future.join(), stems, worldgen)
    }

    /** A server with its levels open. It never ticks; its thread is the one that calls this. */
    fun open(loaded: Loaded): IntegratedServer {
        dev.permalan.compat.AsyncAtRest.beforeCopy()
        creating.set(true)
        try {
            //? if >=1.21.9 {
            /*val progress = net.minecraft.server.level.progress.LoggingLevelLoadListener.forSingleplayer()
            val server = IntegratedServer(
                Thread.currentThread(), mc, access, packs, loaded.stem,
                //? if >=26.1
                //java.util.Optional.empty(),
                mc.services(), progress,
            )
            dev.permalan.compat.WorldgenAtStart.with(server) { (server as dev.permalan.mixin.MinecraftServerAccessor).`permalan$createLevels`() }
            *///?} else {
            val services = net.minecraft.server.Services.create((mc as dev.permalan.mixin.MinecraftAuthAccessor).`permalan$authentication`(), mc.gameDirectory)
            val progress = object : net.minecraft.server.level.progress.ChunkProgressListener {
                override fun updateSpawnPos(center: net.minecraft.world.level.ChunkPos) = Unit
                override fun onStatusChange(pos: net.minecraft.world.level.ChunkPos, status: ChunkStatus?) = Unit
                override fun start() = Unit
                override fun stop() = Unit
            }
            val server = IntegratedServer(Thread.currentThread(), mc, access, packs, loaded.stem, services) { progress }
            dev.permalan.compat.WorldgenAtStart.with(server) { (server as dev.permalan.mixin.MinecraftServerAccessor).`permalan$createLevels`(progress) }
            //?}
            shadows[server] = true
            return server
        } finally {
            creating.remove()
        }
    }

    override fun close() = access.close()

    companion object {
        private val loading = java.util.concurrent.atomic.AtomicInteger()
        private val creating = ThreadLocal<Boolean>()
        private val shadows = java.util.Collections.synchronizedMap(java.util.WeakHashMap<net.minecraft.server.MinecraftServer, Boolean>())
        private val failures = java.util.Collections.synchronizedMap(java.util.WeakHashMap<net.minecraft.server.MinecraftServer, Throwable>())

        /** A server that only repeats a world and never ticks. */
        @JvmStatic
        fun isShadow(server: net.minecraft.server.MinecraftServer): Boolean = creating.get() == true || shadows.containsKey(server)

        /** Data that is loaded ahead belongs to the new world alone, except where a mod keeps it once for the whole game. */
        @JvmStatic
        fun applying(listener: net.minecraft.server.packs.resources.PreparableReloadListener, usual: java.util.concurrent.Executor): java.util.concurrent.Executor =
            if (loading.get() > 0 && dev.permalan.compat.CobblemonAhead.concerns(listener)) dev.permalan.compat.CobblemonAhead.executor(usual) else usual

        @JvmStatic
        fun reading(listener: net.minecraft.server.packs.resources.PreparableReloadListener, usual: net.minecraft.server.packs.resources.ResourceManager): net.minecraft.server.packs.resources.ResourceManager =
            if (loading.get() > 0 && dev.permalan.compat.CobblemonAhead.concerns(listener)) dev.permalan.compat.CobblemonAhead.resources(usual) else usual

        /** A chunk of a shadow world could not be generated: the copy is given up, the game goes on. */
        @JvmStatic
        fun failed(server: net.minecraft.server.MinecraftServer, cause: Throwable) {
            if (isShadow(server)) failures.putIfAbsent(server, cause)
        }

        fun failure(server: net.minecraft.server.MinecraftServer): Throwable? = failures[server]

        /** [step] itself, except that it never fails: then it just does not end, and [failure] says why. */
        @JvmStatic
        fun <T> guarded(server: net.minecraft.server.MinecraftServer, step: CompletableFuture<T>): CompletableFuture<T> {
            if (step.isDone && !step.isCompletedExceptionally) return step
            val out = CompletableFuture<T>()
            step.whenComplete { value, cause -> if (cause == null) out.complete(value) else failed(server, cause) }
            return out
        }

        /** True while a shadow server is being created on this thread: it is not a world the player has opened. */
        @JvmStatic
        fun isCreating(): Boolean = creating.get() == true
    }
}
