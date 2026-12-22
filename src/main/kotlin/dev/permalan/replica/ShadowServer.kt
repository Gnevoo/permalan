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
import net.minecraft.world.level.dimension.LevelStem
import net.minecraft.world.level.storage.LevelStorageSource

/** What it takes to open a world without the game's loading screen: a server for the shadow, or data loaded ahead. */
class ShadowServer(private val mc: Minecraft, levelId: String) : AutoCloseable {
    val access: LevelStorageSource.LevelStorageAccess = mc.levelSource.createAccess(levelId)
    val packs: PackRepository = ServerPacksSource.createPackRepository(access)

    /** Registries for one server. They cannot be shared: some mods change them once per server and refuse a second time. */
    inner class Loaded(val stem: WorldStem, private val stems: Registry<LevelStem>, private val worldgen: HolderLookup.Provider) {
        /** The same data with the world's settings as level.dat has them now. */
        fun refreshed(): WorldStem {
            val data = LevelStorageSource.getLevelDataAndDimensions(access.dataTag, stem.worldData().dataConfiguration, stems, worldgen)
            return WorldStem(stem.resourceManager(), stem.dataPackResources(), stem.registries(), data.worldData())
        }
    }

    /** Blocks this thread, and does on it what Minecraft would do on the render thread, so the game does not stutter. */
    fun load(): Loaded {
        val data = access.dataTag
        val here = LinkedBlockingQueue<Runnable>()
        val init = WorldLoader.InitConfig(
            LevelStorageSource.getPackConfig(data, packs, false),
            Commands.CommandSelection.INTEGRATED,
            net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER,
        )
        lateinit var stems: Registry<LevelStem>
        lateinit var worldgen: HolderLookup.Provider
        val future: CompletableFuture<WorldStem> = WorldLoader.load(init, { ctx ->
            stems = ctx.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM)
            worldgen = ctx.datapackWorldgen()
            val d = LevelStorageSource.getLevelDataAndDimensions(data, ctx.dataConfiguration(), stems, worldgen)
            WorldLoader.DataLoadOutput(d.worldData(), d.dimensions().dimensionsRegistryAccess())
        }, ::WorldStem, Util.backgroundExecutor(), { here.add(it) })
        while (!future.isDone) here.poll(20, TimeUnit.MILLISECONDS)?.run()
        return Loaded(future.join(), stems, worldgen)
    }

    /** A server with its levels open. It never ticks; its thread is the one that calls this. */
    fun open(loaded: Loaded): IntegratedServer {
        creating.set(true)
        try {
            val server = IntegratedServer(
                Thread.currentThread(), mc, access, packs, loaded.stem, mc.services(),
                net.minecraft.server.level.progress.LoggingLevelLoadListener.forSingleplayer(),
            )
            (server as dev.permalan.mixin.MinecraftServerAccessor).`permalan$loadLevel`()
            return server
        } finally {
            creating.remove()
        }
    }

    override fun close() = access.close()

    companion object {
        private val creating = ThreadLocal<Boolean>()

        /** True while a shadow server is being created on this thread: it is not a world the player has opened. */
        @JvmStatic
        fun isCreating(): Boolean = creating.get() == true
    }
}
