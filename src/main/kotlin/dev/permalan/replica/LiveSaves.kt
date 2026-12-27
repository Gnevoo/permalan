// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import dev.permalan.compat.CobblemonStores
import dev.permalan.compat.ModStores
import dev.permalan.mixin.EntitySectionsAccessor
import dev.permalan.mixin.EntityStorageAccessor
import dev.permalan.mixin.MinecraftServerAccessor
import dev.permalan.mixin.PlayerDataStorageAccessor
import dev.permalan.mixin.PlayerListAccessor
import dev.permalan.mixin.ServerLevelEntitiesAccessor
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet
import java.nio.file.Path
import java.util.UUID
import java.util.function.Consumer
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.CartographyTableMenu
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.inventory.EnchantmentMenu
import net.minecraft.world.inventory.GrindstoneMenu
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.ItemCombinerMenu
import net.minecraft.world.inventory.LoomMenu
import net.minecraft.world.inventory.MerchantMenu
import net.minecraft.world.inventory.MerchantResultSlot
import net.minecraft.world.inventory.ResultContainer
import net.minecraft.world.inventory.ResultSlot
import net.minecraft.world.inventory.StonecutterMenu
import net.minecraft.world.item.ItemStack

/**
 * Minecraft stores players, chests and creatures every few seconds or minutes. The next host can only go on from the
 * very moment this computer disappears when it has them all the time. So a few times a second, or less often where that
 * takes long, everything between which something can have moved is taken in one go ([point]): the players, all containers and machines that have changed, the creatures
 * and items around them. The other creatures follow bit by bit ([tick]), in a small part of the server's time.
 *
 * All this only goes to the next host: the files of this world stay Minecraft's business, and may be being copied for
 * the cloud. Server thread.
 */
class LiveSaves(private val server: MinecraftServer, root: Path, private val recorder: HostRecorder) {
    /** Compressed on the disk, by the path of the file. [stores]: other files may have changed too. */
    class Point(
        val players: Map<String, CompoundTag>,
        val blocks: Map<ColumnKey, List<CompoundTag>>,
        val time: CompoundTag,
        val stores: Boolean,
    )

    private val storage = (server as MinecraftServerAccessor).storageSource
    private val base = root.toAbsolutePath().normalize()
    private val playerFolder = relative(
        ((server.playerList as PlayerListAccessor).`permalan$storage`() as PlayerDataStorageAccessor).`permalan$folder`().toPath(),
    )

    private fun relative(path: Path): String = base.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/')

    /** Where mods and the game keep what belongs to a whole dimension or world, and Cobblemon the Pokémon. */
    val stores: List<String> = (server.allLevels.map { relative(storage.getDimensionPath(it.dimension()).resolve("data")) } + "data").distinct() +
        if (CobblemonStores.present) CobblemonStores.folders else emptyList()

    /** The files are being copied for the cloud. */
    private val copying: Boolean get() = server.allLevels.any { it.noSave }

    // ---- a few times a second

    private var pointAt = 0L
    private var storesAt = 0L

    /** Where each player was at the last point: what they took there may have come a long way since. */
    private val before = HashMap<UUID, Pair<ServerLevel, BlockPos>>()

    /** How many there have been, and the server's time they took. */
    var points = 0
        private set
    var cost = 0L
        private set

    /** [free]: the last one has already left this computer. [opening]: nobody works on them yet, and they pile up there. */
    fun pointDue(free: Boolean, opening: Boolean): Boolean = System.nanoTime().let {
        it >= pointAt + (if (opening) OPENING_NANOS else 0L) && (free || it - pointAt > SELDOM_NANOS)
    }

    fun point(): Point {
        val t0 = System.nanoTime()
        val players = HashMap<String, CompoundTag>()
        val around = HashMap<ServerLevel, HashSet<Long>>()
        val stood = HashMap<ServerLevel, HashSet<BlockPos>>()
        for (player in ArrayList(server.playerList.players)) {
            val level = player.level() as? ServerLevel ?: continue
            val here = level to player.blockPosition()
            for ((l, at) in setOfNotNull(here, before.put(player.uuid, here))) {
                stood.getOrPut(l) { HashSet() }.add(at)
                val columns = around.getOrPut(l) { HashSet() }
                for (dx in -1..1) for (dz in -1..1) columns.add(pack((at.x shr 4) + dx, (at.z shr 4) + dz))
            }
            players["$playerFolder/${player.stringUUID}.dat"] = data(player)
        }
        val blocks = blocks(around, stood, t0)
        for ((level, all) in takeCrossed()) {
            if (level.server !== server) continue
            for ((from, to) in all.ways) {
                // Where the creatures of the new chunk have not been read yet they cannot be stored: both wait for that.
                if (isLoaded(level, to) || creatures(level, to)) around.getOrPut(level) { HashSet() }.run { add(from); add(to) }
                else crossed(level, x(from), z(from), x(to), z(to))
            }
        }
        for ((level, columns) in around) for (c in columns) creatures(level, c)
        val online = server.playerList.players.mapTo(HashSet()) { it.uuid }
        before.keys.retainAll(online)
        val time = time()
        val took = System.nanoTime() - t0
        val stores = stores()
        // Together with the stores as long as that is not too seldom: something may go from a player into one of them.
        val all = System.nanoTime() - t0
        pointAt = t0 + maxOf(POINT_NANOS, took * POINT_SHARE, minOf(all * STORES_SHARE, SELDOM_NANOS))
        points++
        cost += all
        return Point(players, blocks, time, stores)
    }

    /** What has changed since the last time, and in [around] also where it is: a hopper may just have taken an item there. */
    private fun blocks(
        around: MutableMap<ServerLevel, HashSet<Long>>, stood: Map<ServerLevel, Set<BlockPos>>, since: Long,
    ): Map<ColumnKey, List<CompoundTag>> {
        val out = LinkedHashMap<ColumnKey, MutableList<CompoundTag>>()
        for ((level, all) in takeChanged()) {
            if (level.server !== server) continue
            // Those the players may have put something into or taken it out of cannot wait: what they have now is taken as well.
            val players = stood[level].orEmpty()
            val (near, others) = all.partition { at -> BlockPos.of(at).let { pos -> players.any { it.closerThan(pos, REACH) } } }
            val inOrder = near + others
            for ((n, at) in inOrder.withIndex()) {
                if (n >= near.size && n % 16 == 15 && System.nanoTime() - since > BLOCKS_NANOS) { // the rest goes first the next time
                    for (left in inOrder.drop(n)) changed(level, BlockPos.of(left))
                    break
                }
                val pos = BlockPos.of(at)
                val chunk = level.chunkSource.getChunkNow(pos.x shr 4, pos.z shr 4) ?: continue
                //? if >=1.20.5 {
                val tag = chunk.getBlockEntityNbtForSaving(pos, server.registryAccess()) ?: continue
                //?} else
                //val tag = chunk.getBlockEntityNbtForSaving(pos) ?: continue
                out.getOrPut(ColumnKey(recorder.folder(level), pos.x shr 4, pos.z shr 4)) { ArrayList() }.add(tag)
                around.getOrPut(level) { HashSet() }.add(pack(pos.x shr 4, pos.z shr 4))
            }
        }
        return out
    }

    /** As level.dat calls it, which is only written now and then. */
    private fun time(): CompoundTag {
        val out = CompoundTag()
        val data = server.worldData.overworldData()
        out.putLong("Time", data.gameTime)
        //? if <26.1 {
        out.putLong("DayTime", data.dayTime)
        out.putInt("clearWeatherTime", data.clearWeatherTime)
        out.putInt("rainTime", data.rainTime)
        out.putBoolean("raining", data.isRaining)
        out.putInt("thunderTime", data.thunderTime)
        out.putBoolean("thundering", data.isThundering)
        //?}
        return out
    }

    /** Backpacks and the like, whose contents are not in the item. Only what has changed is written. */
    private fun stores(): Boolean {
        val t0 = System.nanoTime()
        if (t0 < storesAt || copying) return false
        guarded { BackgroundSaves.saveData(server) }
        ModStores.save(server, all = false)
        val took = (System.nanoTime() - t0) * STORES_SHARE
        storesAt = if (took < SELDOM_NANOS) 0L else t0 + took
        return true
    }

    /**
     * With what the player holds with the mouse or has on a crafting grid or an anvil, in free places of the inventory:
     * the game only puts it back there when they close it, and it would be lost.
     */
    private fun data(player: ServerPlayer): CompoundTag {
        val loose = ArrayList<ItemStack>()
        for (menu in setOf<AbstractContainerMenu>(player.inventoryMenu, player.containerMenu)) {
            if (!menu.carried.isEmpty) loose.add(menu.carried)
            if (GIVES_BACK.none { it.isInstance(menu) }) continue
            for (slot in menu.slots) {
                val own = slot.container is Inventory || slot.container is ResultContainer || slot is ResultSlot || slot is MerchantResultSlot
                // A mod's crafting station made from the game's: what lies there stays there, and would be there twice.
                val stays = !slot.container.javaClass.name.startsWith("net.minecraft.")
                if (!own && !stays && slot.hasItem()) loose.add(slot.item)
            }
        }
        if (loose.isEmpty()) return saved(player)
        val inventory = player.inventory
        val used = ArrayList<Int>()
        try {
            for (item in loose) {
                val free = inventory.freeSlot
                if (free < 0) break
                inventory.setItem(free, item)
                used.add(free)
            }
            return saved(player)
        } finally {
            for (slot in used) inventory.setItem(slot, ItemStack.EMPTY)
        }
    }

    private fun saved(player: ServerPlayer): CompoundTag {
        //? if >=1.21.6 {
        /*net.minecraft.util.ProblemReporter.ScopedCollector(player.problemPath(), LOG).use { problems ->
            val out = net.minecraft.world.level.storage.TagValueOutput.createWithContext(problems, player.registryAccess())
            player.saveWithoutId(out)
            return out.buildResult()
        }
        *///?} else
        return player.saveWithoutId(CompoundTag())
    }

    // ---- every tick

    private val todo = ArrayDeque<Pair<ServerLevel, LongIterator>>()
    private var roundAt = 0L

    /** Another mod stores the creatures. */
    private var foreign = false
    private var levelAt = System.nanoTime() + LEVEL_NANOS

    /** Goes on with the creatures. True when files of the whole world have been written. */
    fun tick(): Boolean {
        val t0 = System.nanoTime()
        if (todo.isEmpty()) {
            if (t0 >= levelAt && !copying) {
                saveLevel()
                val now = System.nanoTime()
                levelAt = now + maxOf(LEVEL_NANOS, (now - t0) * POINT_SHARE)
                return true
            }
            if (t0 - roundAt < ROUND_NANOS) return false
            roundAt = t0
            for (level in server.allLevels) {
                if (level.players().isNotEmpty()) todo.add(level to sections(level).`permalan$columns`().toLongArray().iterator())
            }
        }
        while (System.nanoTime() - t0 < TICK_NANOS) {
            val (level, columns) = todo.firstOrNull() ?: break
            if (!columns.hasNext()) todo.removeFirst()
            else columns.nextLong().let { if (!waits(level, it)) creatures(level, it) }
        }
        return false
    }

    private fun sections(level: ServerLevel) = (level as ServerLevelEntitiesAccessor).`permalan$entities`() as EntitySectionsAccessor

    private fun isLoaded(level: ServerLevel, at: Long): Boolean =
        (level as ServerLevelEntitiesAccessor).`permalan$entities`().areEntitiesLoaded(at)

    /** False when they are only being read now. */
    private fun creatures(level: ServerLevel, at: Long): Boolean {
        val sections = sections(level)
        val storage = sections.`permalan$storage`()
        val empty = (storage as? EntityStorageAccessor)?.`permalan$empty`() ?: run {
            if (!foreign) PermaLan.LOG.warn("Replica: creatures are stored by {}: the next host only has them as of the last save", storage.javaClass.name)
            foreign = true
            return true
        }
        val known = empty.contains(at)
        var done = true
        recorder.recordOnly { done = sections.`permalan$store`(at, Consumer<Any> {}) }
        // Nothing has been written, so it must not take it for written.
        if (!known) empty.remove(at)
        return done
    }

    /** Time, weather and rules. */
    private fun saveLevel() = guarded {
        //? if >=26.1 {
        /*storage.saveDataTag(server.worldData, server.singleplayerProfile?.id)
        *///?} else
        storage.saveDataTag(server.registryAccess(), server.worldData, server.playerList.singleplayerData)
    }

    private fun guarded(action: () -> Unit) = try {
        action()
    } catch (e: Exception) {
        PermaLan.LOG.warn("Replica: a mod could not store its data: {}", e.toString())
    }

    companion object {
        /** What is taken in one go may take this part of the time between two of them: 1/40. */
        private const val POINT_SHARE = 40L

        /** With the stores of the mods it may take more: what is lost in a power cut is what has happened in between. */
        private const val STORES_SHARE = 20L
        private const val POINT_NANOS = 240_000_000L
        private const val SELDOM_NANOS = 950_000_000L
        private const val OPENING_NANOS = 1_500_000_000L
        private const val TICK_NANOS = 800_000L

        private const val BLOCKS_NANOS = 12_000_000L

        /** As far as a player gets with the hand, and some more for those who move. */
        private const val REACH = 10.0

        /** All creatures are taken again after this time, if it takes less. */
        private const val ROUND_NANOS = 2_000_000_000L
        private const val LEVEL_NANOS = 10_000_000_000L

        //? if >=1.21.6
        //private val LOG = com.mojang.logging.LogUtils.getLogger()

        /** What lies in them belongs to the player who has them open. */
        private val GIVES_BACK = listOf(
            InventoryMenu::class.java, CraftingMenu::class.java, ItemCombinerMenu::class.java, EnchantmentMenu::class.java,
            GrindstoneMenu::class.java, LoomMenu::class.java, CartographyTableMenu::class.java, StonecutterMenu::class.java,
            MerchantMenu::class.java,
        )

        private var changed = HashMap<ServerLevel, LongLinkedOpenHashSet>()

        /** Whether anybody wants to know. */
        @Volatile
        @JvmStatic
        var watching = false
            set(value) {
                field = value
                if (!value) {
                    takeChanged()
                    takeCrossed()
                }
            }

        /** Any thread: this chest, or machine, or whatever it is, has something new to save. */
        @JvmStatic
        fun changed(level: ServerLevel, pos: BlockPos) {
            if (watching) synchronized(SIDE) { changed.getOrPut(level) { LongLinkedOpenHashSet() }.add(pos.asLong()) }
        }

        private fun takeChanged(): Map<ServerLevel, LongLinkedOpenHashSet> = synchronized(SIDE) { changed.also { changed = HashMap() } }

        private class Crossed {
            val ways = HashSet<Pair<Long, Long>>()
            val columns = HashSet<Long>()
        }

        private var crossed = HashMap<ServerLevel, Crossed>()

        /** Any thread: a creature has gone from one chunk to another. One without the other would lose or double it. */
        @JvmStatic
        fun crossed(level: ServerLevel, x: Int, z: Int, toX: Int, toZ: Int) {
            if (!watching) return
            val way = pack(x, z) to pack(toX, toZ)
            synchronized(SIDE) { crossed.getOrPut(level) { Crossed() }.run { if (ways.add(way)) columns.addAll(way.toList()) } }
        }

        private fun waits(level: ServerLevel, at: Long): Boolean = synchronized(SIDE) { crossed[level]?.columns?.contains(at) == true }
        private fun takeCrossed(): Map<ServerLevel, Crossed> = synchronized(SIDE) { crossed.also { crossed = HashMap() } }
        private val SIDE = Any()

        private fun pack(x: Int, z: Int): Long = (x.toLong() and 0xFFFFFFFFL) or (z.toLong() shl 32)
        private fun x(at: Long): Int = at.toInt()
        private fun z(at: Long): Int = (at ushr 32).toInt()
    }
}
