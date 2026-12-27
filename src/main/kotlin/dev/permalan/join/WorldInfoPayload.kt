// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.join

import net.minecraft.network.FriendlyByteBuf
//? if >=1.20.5 {
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?}

/**
 * Host → guest, on join: "this server is the permanent world [cloudId]". No cloud credentials: a
 * guest can only use it if it already has an account for that world (it joined with the invite
 * before, or hosted it). Lets a guest who came in through the vanilla LAN list still get the
 * "keep playing?" handoff when the host leaves.
 */
data class WorldInfoPayload(val cloudId: String, val worldName: String)
//? if >=1.20.5
    : CustomPacketPayload
{
    fun write(buf: FriendlyByteBuf) {
        buf.writeUtf(cloudId)
        buf.writeUtf(worldName)
    }

    //? if >=1.20.5
    override fun type() = TYPE

    companion object {
        @JvmField
        val ID = dev.hopline.compat.resourceId("permalan", "world_info")

        @JvmStatic
        fun read(buf: FriendlyByteBuf) = WorldInfoPayload(buf.readUtf(), buf.readUtf())

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<WorldInfoPayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, WorldInfoPayload> =
            StreamCodec.of({ buf, p -> p.write(buf) }, ::read)
        //?}
    }
}
