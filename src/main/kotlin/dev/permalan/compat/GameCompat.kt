// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import com.mojang.authlib.GameProfile
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
//? if >=1.13 && <1.14 {
/*import net.minecraft.server.level.ServerChunkCache
import net.minecraft.server.level.ServerLevel
*///?}
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.players.PlayerList
//? if >=1.13 && <1.14 {
/*import net.minecraft.world.chunk.storage.AnvilChunkLoader
import net.minecraft.world.storage.ThreadedFileIOBase
*///?}

// Parts of the game whose names or types changed between Minecraft versions.

/** The translation key of [text], or null when it is no translation. */
fun translationKey(text: Component): String? =
    //? if >=1.19 {
    (text.contents as? net.minecraft.network.chat.contents.TranslatableContents)?.key
    //?} else
    /*(text as? net.minecraft.network.chat.TranslatableComponent)?.key*/

/** Whether players can hurt each other: a game rule from 1.21.9 on, always on in singleplayer before. */
fun pvpAllowed(server: IntegratedServer): Boolean =
    //? if >=1.21.11 {
    /*server.overworld().gameRules.get(net.minecraft.world.level.gamerules.GameRules.PVP)
    *///?} else if >=1.21.9 {
    /*server.overworld().gameRules.getBoolean(net.minecraft.world.level.GameRules.RULE_PVP)
    *///?} else
    server.isPvpAllowed

/** Shows [text] in the chat of everyone who plays. */
fun PlayerList.broadcast(text: Component) =
    //? if >=1.19 {
    broadcastSystemMessage(text, false)
    //?} else if >=1.16 {
    /*broadcastMessage(text, net.minecraft.network.chat.ChatType.SYSTEM, net.minecraft.Util.NIL_UUID)
    *///?} else
    /*broadcastMessage(text)*/

val ServerPlayer.remote: java.net.SocketAddress?
    get() =
        //? if >=1.19.4 {
        connection.remoteAddress
        //?} else
        /*connection.connection.remoteAddress*/

/** Whether [this] is the player on the computer that runs the world. Its connection does not go through the network. */
val ServerPlayer.isOnThisComputer: Boolean get() = remote is io.netty.channel.local.LocalAddress

/** Shows [text] in the player's chat. */
fun ServerPlayer.tell(text: Component) =
    //? if >=1.19 {
    sendSystemMessage(text)
    //?} else if >=1.16 {
    /*sendMessage(text, net.minecraft.Util.NIL_UUID)
    *///?} else
    /*sendMessage(text)*/

/** The player's UUID in the world it is in, which may be neither its Mojang nor its offline one. */
fun ownUuid(mc: Minecraft): java.util.UUID? = mc.player?.uuid

/** Runs [command] (without the slash) on the server, as if the player had typed it. */
fun runServerCommand(mc: Minecraft, command: String) {
    //? if >=1.19.3 {
    mc.connection?.sendCommand(command)
    //?} else if >=1.19 {
    /*mc.player?.commandUnsigned(command)
    *///?} else
    /*mc.player?.chat("/$command")*/
}

/** Runs [command] (with its slash) when clicked, also one of the client. */
fun runCommandClick(command: String): net.minecraft.network.chat.ClickEvent =
    //? if >=1.21.5 {
    /*net.minecraft.network.chat.ClickEvent.RunCommand(command)
    *///?} else
    net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, command)

/** Everyone who plays, as this client sees them. */
fun onlineProfiles(mc: Minecraft): List<GameProfile> = mc.connection?.onlinePlayers.orEmpty().map { it.profile }

/** The icon of a server-list entry, as PNG bytes. */
var ServerData.icon: ByteArray?
    //? if >=1.19.4 {
    get() = iconBytes
    // null is how vanilla clears a server icon; 1.21.1's mappings just mark the parameter non-null.
    @Suppress("TYPE_MISMATCH_BASED_ON_JAVA_ANNOTATIONS")
    set(value) = setIconBytes(value)
    //?} else {
    /*get() = iconB64?.let { runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull() }
    set(value) {
        iconB64 = value?.let { java.util.Base64.getEncoder().encodeToString(it) }
    }
    *///?}

/** The texts of a server-list entry: the description, the player count and what hovering over the count shows. */
fun ServerData.showStatus(motd: Component, players: Component, hover: List<Component>, version: Component) {
    //? if >=1.16 {
    this.motd = motd
    status = players
    playerList = hover
    this.version = version
    //?} else {
    /*this.motd = motd.coloredString
    status = players.coloredString
    playerList = hover.joinToString("\n") { it.coloredString }
    this.version = version.coloredString
    *///?}
}

/** Adds an entry the player sees in the list. */
fun ServerList.addVisible(data: ServerData) =
    //? if >=1.19 {
    add(data, false)
    //?} else
    /*add(data)*/

/** Changes the icon other players see for a running world. */
fun setServerIcon(server: MinecraftServer, png: ByteArray) {
    //? if >=1.19.4 {
    (server as dev.permalan.mixin.MinecraftServerStatusIconAccessor)
        .setStatusIcon(net.minecraft.network.protocol.status.ServerStatus.Favicon(png))
    //?} else
    /*server.status.setFavicon("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png))*/
}

/** The players' connections, also of those the player list no longer has. */
fun MinecraftServer.openConnections(): List<net.minecraft.network.Connection>? =
    //? if >=1.18 {
    connection?.connections
    //?} else
    /*connection?.let { (it as dev.permalan.mixin.ServerConnectionsAccessor).`permalan$connections`() }*/

/** Where the world that is running keeps its files. */
val MinecraftServer.worldFolder: java.nio.file.Path
    //? if >=1.16 {
    get() = (this as dev.permalan.mixin.MinecraftServerAccessor).storageSource.getLevelPath(net.minecraft.world.level.storage.LevelResource.ROOT)
    //?} else
    /*get() = getWorldPath(dev.hopline.compat.legacy.LevelResource.ROOT)*/

/** The name of that folder. */
val MinecraftServer.worldId: String
    get() =
        //? if >=1.16 {
        (this as dev.permalan.mixin.MinecraftServerAccessor).storageSource.levelId
        //?} else
        /*levelIdName*/

/** What vanilla's own autosave does. */
fun MinecraftServer.savePlayersAndChunks() {
    //? if >=1.18 {
    saveEverything(true, false, false)
    //?} else if >=1.14 || <1.13 {
    /*playerList.saveAll()
    saveAllChunks(true, false, false)
    *///?} else {
    /*playerList.saveAll()
    saveAllChunks(true)
    *///?}
}

//? if <1.14 {
/*/^* Chunks that wait in memory although the writing thread is not going to look at them (see ServerLevelMixin). ^/
fun queueLeftoverChunks(level: ServerLevel): Boolean {
    val loader = (level.chunkSource as ServerChunkCache).chunkLoader as? AnvilChunkLoader ?: return false
    if (loader.pendingSaveCount == 0) return false
    ThreadedFileIOBase.getThreadedIOInstance().queueIO(loader)
    return true
}

/^* Waits until every chunk saved so far is in its file: one thread writes them all, with a rest after each. ^/
fun finishChunkWrites(server: MinecraftServer) {
    val io = ThreadedFileIOBase.getThreadedIOInstance()
    do {
        io.waitForFinish()
    } while (server.isRunning && server.allLevels.count(::queueLeftoverChunks) > 0)
}
*///?}

/** Whether [text] is an address the game can connect to. */
fun isServerAddress(text: String): Boolean =
    //? if >=1.17 {
    net.minecraft.client.multiplayer.resolver.ServerAddress.isValidAddress(text)
    //?} else
    /*runCatching { !java.net.IDN.toASCII(net.minecraft.client.multiplayer.ServerAddress.parseString(text).host).isNullOrBlank() }.getOrDefault(false)*/

//? if <1.17 {
/*fun worldIconFile(server: MinecraftServer): java.nio.file.Path? = server.worldScreenshotFile?.toPath()
*///?} else if <1.19 {
fun worldIconFile(server: MinecraftServer): java.nio.file.Path? = server.worldScreenshotFile.orElse(null)
//?}

//? if <1.19 {
/*fun profileId(mc: Minecraft): java.util.UUID = mc.user.gameProfile.id

/^* Whoever plays on this computer, who is the host. ^/
fun hostProfileOf(@Suppress("UNUSED_PARAMETER") server: IntegratedServer): GameProfile? = Minecraft.getInstance().user.gameProfile
*///?}

//? if >=1.15 && <26.3 {
/** The system's own dialog to open an image: its path, or null. Never on the render thread, it waits for the player. */
fun chooseImageFile(title: String, kind: String): String? =
    org.lwjgl.system.MemoryStack.stackPush().use { stack ->
        val patterns = stack.pointers(
            org.lwjgl.system.MemoryUtil.memAddress(stack.UTF8("*.png")),
            org.lwjgl.system.MemoryUtil.memAddress(stack.UTF8("*.jpg")),
            org.lwjgl.system.MemoryUtil.memAddress(stack.UTF8("*.jpeg")),
        )
        org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(title, null, patterns, kind, false)
    }
//?}

//? if <1.16 {
/*/^* Calls [action] with the files dropped onto the window, until it is null. Screens hear of them from 1.16 on. ^/
fun onFilesDropped(action: ((List<java.nio.file.Path>) -> Unit)?) {
    val callback = action?.let {
        org.lwjgl.glfw.GLFWDropCallback.create { _, count, names ->
            it((0 until count).map { i -> java.nio.file.Paths.get(org.lwjgl.glfw.GLFWDropCallback.getName(names, i)) })
        }
    }
    org.lwjgl.glfw.GLFW.glfwSetDropCallback(Minecraft.getInstance().window.window, callback)?.free()
}
*///?}
