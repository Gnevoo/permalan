// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import com.mojang.authlib.GameProfile
import dev.hopline.compat.leaveWorld as leaveWorldNow
import dev.hopline.mc.MultiLineLabel
import dev.permalan.mc.gui.ContainerObjectSelectionList
import dev.permalan.mc.gui.EditBox
import dev.permalan.mc.gui.ModernScreen
import net.minecraft.block.Block
import net.minecraft.client.Minecraft
import net.minecraft.client.audio.PositionedSoundRecord
import net.minecraft.client.audio.SoundHandler
import net.minecraft.client.gui.FontRenderer
import net.minecraft.client.gui.GuiScreen
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.entity.EntityList
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.entity.player.EntityPlayerMP
import net.minecraft.entity.player.PlayerCapabilities
import net.minecraft.item.Item
import net.minecraft.nbt.NBTBase
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.network.NetworkManager
import net.minecraft.server.MinecraftServer
import net.minecraft.server.integrated.IntegratedServer
import net.minecraft.server.management.PlayerList
import net.minecraft.server.management.UserListWhitelist
import net.minecraft.server.management.UserListWhitelistEntry
import net.minecraft.util.ResourceLocation
import net.minecraft.util.SoundEvent
import net.minecraft.util.text.ITextComponent
import net.minecraft.util.text.Style
import net.minecraft.util.text.TextComponentString
import net.minecraft.util.text.TextFormatting
import net.minecraft.world.EnumDifficulty
import net.minecraft.world.WorldServer
import net.minecraft.world.storage.WorldInfo
import net.minecraftforge.fml.common.StartupQuery
import org.lwjgl.input.Mouse
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture

// Modern names that Hopline's layer for 1.12.2 (dev.hopline.mc) does not have.

object SharedConstants {
    class Version(val worldVersion: Int, val name: String)

    fun getCurrentVersion(): Version = Version(1343, "1.12.2")
}

object GameType {
    val SURVIVAL = net.minecraft.world.GameType.SURVIVAL
    fun byName(name: String, default: net.minecraft.world.GameType): net.minecraft.world.GameType =
        net.minecraft.world.GameType.parseGameTypeWithDefault(name, default)
}

object Difficulty {
    val NORMAL = EnumDifficulty.NORMAL
    fun byName(name: String): EnumDifficulty? = EnumDifficulty.values().firstOrNull { it.name.equals(name, ignoreCase = true) }
}

class Window(private val mc: Minecraft) {
    val screenWidth: Int get() = mc.displayWidth
    val screenHeight: Int get() = mc.displayHeight
    val guiScaledWidth: Int get() = ScaledResolution(mc).scaledWidth
    val guiScaledHeight: Int get() = ScaledResolution(mc).scaledHeight
}

val Minecraft.window: Window get() = Window(this)

object MouseHandler {
    fun xpos(): Double = Mouse.getX().toDouble()
    fun ypos(): Double = (Minecraft.getMinecraft().displayHeight - Mouse.getY() - 1).toDouble()
}

@Suppress("UnusedReceiverParameter")
val Minecraft.mouseHandler: MouseHandler get() = MouseHandler

fun EditBox.textFormatter(format: (String, Int) -> dev.hopline.mc.FormattedCharSequence) = setFormatter(format)

var ContainerObjectSelectionList<*>.scrollY: Double
    get() = scrollAmount
    set(value) {
        scrollAmount = value
    }

/** Opens a world of this computer. Unlike Hopline's it does not look in the world list, which has no permanent worlds. */
@Suppress("UNUSED_PARAMETER")
fun Minecraft.openLocalWorld(levelId: String, lastScreen: GuiScreen?, onCancel: () -> Unit) = OutsideTaskQueue.run {
    val info = checkNotNull(saveLoader.getWorldInfo(levelId)) { "World $levelId cannot be read" }
    try {
        launchIntegratedServer(levelId, info.worldName, null)
    } catch (_: StartupQuery.AbortedException) {
        // The player answered no to one of Forge's questions about the world
    }
}

/** Hopline's, but never while the game runs its scheduled tasks: it waits for the server to stop. */
fun Minecraft.leaveWorld(screen: GuiScreen) = OutsideTaskQueue.run { leaveWorldNow(screen) }

fun Minecraft.stop() = shutdown()
val Minecraft.isLocalServer: Boolean get() = isIntegratedServerRunning

class Options(private val mc: Minecraft) {
    val languageCode: String get() = mc.gameSettings.language.orEmpty()
}

val Minecraft.options: Options get() = Options(this)

class LevelSource(private val mc: Minecraft) {
    val baseDir: Path get() = mc.saveLoader.getFile(".", ".").toPath().normalize()
}

val Minecraft.levelSource: LevelSource get() = LevelSource(this)
val Minecraft.isPaused: Boolean get() = isGamePaused

object SimpleSoundInstance {
    fun forUI(sound: SoundEvent, pitch: Float): PositionedSoundRecord = PositionedSoundRecord.getMasterRecord(sound, pitch)
}

val Minecraft.soundManager: SoundHandler get() = soundHandler
fun SoundHandler.play(sound: PositionedSoundRecord) = playSound(sound)
fun TextureManager.release(id: ResourceLocation) = deleteTexture(id)

typealias JoinMultiplayerScreen = net.minecraft.client.gui.GuiMultiplayer
typealias DisconnectedScreen = net.minecraft.client.gui.GuiDisconnected
typealias ConnectScreen = net.minecraft.client.multiplayer.GuiConnecting

val GuiScreen.title: ITextComponent get() = (this as? ModernScreen)?.title ?: TextComponentString("")

// --- texts

/** A new one each time: a text changes the style it is given. */
val NO_STYLE: Style get() = Style()

fun formattingOf(code: Char): TextFormatting? =
    TextFormatting.values().firstOrNull { it.toString()[1] == code.lowercaseChar() }

/** A colour takes bold, italic and the others away, as the codes in a text do. */
fun Style.applyLegacyFormat(format: TextFormatting): Style = when (format) {
    TextFormatting.RESET -> Style()
    TextFormatting.OBFUSCATED -> createShallowCopy().setObfuscated(true)
    TextFormatting.BOLD -> createShallowCopy().setBold(true)
    TextFormatting.STRIKETHROUGH -> createShallowCopy().setStrikethrough(true)
    TextFormatting.UNDERLINE -> createShallowCopy().setUnderlined(true)
    TextFormatting.ITALIC -> createShallowCopy().setItalic(true)
    else -> Style().setColor(format)
}

fun ITextComponent.withStyle(style: Style): ITextComponent = setStyle(style)

fun FontRenderer.substrByWidth(text: ITextComponent, width: Int): ITextComponent =
    TextComponentString(trimStringToWidth(text.formattedText, width))

val MultiLineLabel.lineCount: Int get() = lineCount()
val MultiLineLabel.Companion.EMPTY: MultiLineLabel get() = create(Minecraft.getMinecraft().fontRenderer, TextComponentString(""), 1, 0)
fun MultiLineLabel.Companion.create(font: FontRenderer, text: ITextComponent, width: Int): MultiLineLabel = create(font, text, width, Int.MAX_VALUE)

// --- server list

var ServerData.versionText: ITextComponent
    get() = TextComponentString(gameVersion.orEmpty())
    set(value) {
        gameVersion = value.formattedText
    }
var ServerData.playerLines: List<ITextComponent>
    get() = playerList.orEmpty().lines().map(::TextComponentString)
    set(value) {
        playerList = value.joinToString("\n") { it.formattedText }
    }
var ServerData.protocol: Int
    get() = version
    set(value) {
        version = value
    }

fun ServerList.remove(data: ServerData) {
    val index = (0 until countServers()).firstOrNull { getServerData(it) === data } ?: return
    removeServerData(index)
}

// --- files and registries

object NbtIo

fun NBTTagCompound.putString(key: String, value: String) = setString(key, value)
fun NBTTagCompound.put(key: String, value: NBTBase) = setTag(key, value)
fun NBTTagCompound.getInt(key: String): Int = getInteger(key)

object Registry {
    class Names(private val names: () -> Set<ResourceLocation>) {
        fun keySet(): Set<ResourceLocation> = names()
    }

    val BLOCK = Names { Block.REGISTRY.keys }
    val ITEM = Names { Item.REGISTRY.keys }
    val ENTITY_TYPE = Names { EntityList.getEntityNameList() }
}

// --- players

val EntityPlayer.uuid: UUID get() = uniqueID
val EntityPlayer.abilities: PlayerCapabilities get() = capabilities
var PlayerCapabilities.invulnerable: Boolean
    get() = disableDamage
    set(value) {
        disableDamage = value
    }

fun EntityPlayerMP.onUpdateAbilities() = sendPlayerAbilities()

/** The whitelist by its names, which is all 1.12.2 tells about it. */
class WhiteList(private val list: UserListWhitelist) {
    val entries: List<String> get() = list.keys.toList()

    fun remove(name: String) {
        list.getByName(name)?.let(list::removeEntry)
    }

    fun add(entry: UserListWhitelistEntry) = list.addEntry(entry)
    fun isWhiteListed(profile: GameProfile): Boolean = list.getEntry(profile) != null
}

val PlayerList.whiteList: WhiteList get() = WhiteList(whitelistedPlayers)

// --- server

typealias ServerLevel = WorldServer

val MinecraftServer.isStopped: Boolean get() = isServerStopped
val WorldInfo.loadedPlayerTag: NBTTagCompound? get() = playerNBTTagCompound
val MinecraftServer.isRunning: Boolean get() = isServerRunning
val MinecraftServer.tickCount: Int get() = (this as MinecraftServerAccessor).`permalan$tickCount`()
val MinecraftServer.runningThread: Thread get() = (this as MinecraftServerAccessor).`permalan$thread`()
val MinecraftServer.allLevels: List<WorldServer> get() = worlds.filterNotNull()
var WorldServer.noSave: Boolean
    get() = disableLevelSaving
    set(value) {
        disableLevelSaving = value
    }

/** Runs [task] on the server's thread, at once when this is it. */
fun MinecraftServer.submit(task: Runnable): CompletableFuture<Void?> {
    val done = CompletableFuture<Void?>()
    addScheduledTask {
        try {
            task.run()
            done.complete(null)
        } catch (e: Throwable) {
            done.completeExceptionally(e)
        }
    }
    return done
}

fun MinecraftServer.submit(task: () -> Unit): CompletableFuture<Void?> = submit(Runnable(task))
fun MinecraftServer.setDifficulty(difficulty: EnumDifficulty, @Suppress("UNUSED_PARAMETER") force: Boolean) = setDifficultyForAllWorlds(difficulty)
fun MinecraftServer.setMotd(text: String) = setMOTD(text)
fun IntegratedServer.setDefaultGameType(type: net.minecraft.world.GameType) = setGameType(type)

val NetworkManager.isConnected: Boolean get() = isChannelOpen
val NetworkManager.isMemoryConnection: Boolean get() = isLocalChannel
fun PlayerList.sendPlayerPermissionLevel(player: EntityPlayerMP) = updatePermissionLevel(player)
