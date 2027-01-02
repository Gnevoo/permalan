// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import com.mojang.authlib.GameProfile
import dev.hopline.mc.Component
import dev.hopline.mc.LevelResource
import dev.hopline.mc.ServerPlayer
import dev.permalan.mc.ChunkQueue
import dev.permalan.mc.MinecraftServerAccessor
import dev.permalan.mc.playerLines
import dev.permalan.mc.versionText
import dev.permalan.mixin.NetworkSystemAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.network.NetworkManager
import net.minecraft.server.MinecraftServer
import net.minecraft.server.integrated.IntegratedServer
import net.minecraft.server.management.PlayerList
import net.minecraft.util.text.TextComponentTranslation
import net.minecraft.world.WorldServer
import net.minecraft.world.chunk.storage.AnvilChunkLoader
import net.minecraft.world.storage.ThreadedFileIOBase
import java.nio.file.Path
import java.util.Base64

// The 1.12.2 version of src/main/kotlin/dev/permalan/compat/GameCompat.kt: same functions.

fun translationKey(text: Component): String? = (text as? TextComponentTranslation)?.key

fun pvpAllowed(server: IntegratedServer): Boolean = server.isPVPEnabled

fun PlayerList.broadcast(text: Component) = sendMessage(text)

val ServerPlayer.remote: java.net.SocketAddress? get() = connection.netManager.remoteAddress

val ServerPlayer.isOnThisComputer: Boolean get() = connection.netManager.isLocalChannel

fun ServerPlayer.tell(text: Component) = sendMessage(text)

fun ownUuid(mc: Minecraft): java.util.UUID? = mc.player?.uniqueID

fun runServerCommand(mc: Minecraft, command: String) {
    mc.player?.sendChatMessage("/$command")
}

fun runCommandClick(command: String): net.minecraft.util.text.event.ClickEvent =
    net.minecraft.util.text.event.ClickEvent(net.minecraft.util.text.event.ClickEvent.Action.RUN_COMMAND, command)

fun onlineProfiles(mc: Minecraft): List<GameProfile> = mc.connection?.playerInfoMap.orEmpty().map { it.gameProfile }

/** The icon of a server-list entry, as PNG bytes. */
var ServerData.icon: ByteArray?
    get() = base64EncodedIconData?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    set(value) = setBase64EncodedIconData(value?.let { Base64.getEncoder().encodeToString(it) })

/** The texts of a server-list entry: the description, the player count and what hovering over the count shows. */
fun ServerData.showStatus(motd: Component, players: Component, hover: List<Component>, version: Component) {
    serverMOTD = motd.formattedText
    populationInfo = players.formattedText
    playerLines = hover
    versionText = version
}

fun ServerList.addVisible(data: ServerData) = addServerData(data)

fun setServerIcon(server: MinecraftServer, png: ByteArray) {
    server.serverStatusResponse.setFavicon("data:image/png;base64," + Base64.getEncoder().encodeToString(png))
}

fun MinecraftServer.openConnections(): List<NetworkManager>? = networkSystem?.let { (it as NetworkSystemAccessor).`permalan$connections`() }

val MinecraftServer.worldFolder: Path get() = (this as MinecraftServerAccessor).storageSource.getLevelPath(LevelResource.ROOT)

val MinecraftServer.worldId: String get() = (this as MinecraftServerAccessor).storageSource.levelId

fun MinecraftServer.savePlayersAndChunks() {
    playerList.saveAllPlayerData()
    saveAllWorlds(true)
}

fun isServerAddress(text: String): Boolean =
    runCatching { !java.net.IDN.toASCII(net.minecraft.client.multiplayer.ServerAddress.fromString(text).ip).isNullOrBlank() }.getOrDefault(false)

fun worldIconFile(server: MinecraftServer): Path? = server.worldIconFile?.toPath()

fun profileId(mc: Minecraft): java.util.UUID = mc.session.profile.id

fun hostProfileOf(@Suppress("UNUSED_PARAMETER") server: IntegratedServer): GameProfile? = Minecraft.getMinecraft().session.profile

/** Chunks that wait in memory although the writing thread is not going to look at them (see WorldServerMixin). */
fun queueLeftoverChunks(world: WorldServer): Boolean {
    val loader = world.chunkProvider.chunkLoader as? AnvilChunkLoader ?: return false
    if ((loader as ChunkQueue).`permalan$waiting`() == 0) return false
    ThreadedFileIOBase.getThreadedIOInstance().queueIO(loader)
    return true
}

/** Waits until every chunk saved so far is in its file: one thread writes them all, with a rest after each. */
fun finishChunkWrites(server: MinecraftServer) {
    val io = ThreadedFileIOBase.getThreadedIOInstance()
    do {
        io.waitForFinish()
    } while (server.isServerRunning && server.worlds.filterNotNull().count(::queueLeftoverChunks) > 0)
}

/** The system's own dialog to open an image: its path, or null. Never on the render thread, it waits for the player. */
@Suppress("UNUSED_PARAMETER")
fun chooseImageFile(title: String, kind: String): String? {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
    dialog.file = "*.png;*.jpg;*.jpeg" // Windows takes this as the filter; the others use the next line
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("png", "jpg", "jpeg") }
    dialog.isAlwaysOnTop = true
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return java.io.File(dialog.directory ?: "", name).path.also { dialog.dispose() }
}
