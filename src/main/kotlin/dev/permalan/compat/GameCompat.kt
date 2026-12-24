package dev.permalan.compat

import com.mojang.authlib.GameProfile
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.ServerList
import net.minecraft.client.server.IntegratedServer
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.players.PlayerList

// Parts of the game whose names or types changed between Minecraft versions.

/** The translation key of [text], or null when it is no translation. */
fun translationKey(text: Component): String? =
    //? if >=1.19 {
    (text.contents as? net.minecraft.network.chat.contents.TranslatableContents)?.key
    //?} else
    /*(text as? net.minecraft.network.chat.TranslatableComponent)?.key*/

/** Shows [text] in the chat of everyone who plays. */
fun PlayerList.broadcast(text: Component) =
    //? if >=1.19 {
    broadcastSystemMessage(text, false)
    //?} else
    /*broadcastMessage(text, net.minecraft.network.chat.ChatType.SYSTEM, net.minecraft.Util.NIL_UUID)*/

val ServerPlayer.remote: java.net.SocketAddress?
    get() =
        //? if >=1.20 {
        connection.remoteAddress
        //?} else
        /*connection.connection.remoteAddress*/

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

//? if <1.19 {
/*fun profileId(mc: Minecraft): java.util.UUID = mc.user.gameProfile.id

/^* Whoever plays on this computer, who is the host. ^/
fun hostProfileOf(@Suppress("UNUSED_PARAMETER") server: IntegratedServer): GameProfile? = Minecraft.getInstance().user.gameProfile
*///?}
