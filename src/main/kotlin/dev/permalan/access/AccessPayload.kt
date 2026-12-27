// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import net.minecraft.network.FriendlyByteBuf
//? if >=1.20.5 {
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?}

/**
 * Host → guest: what this player may do in the permanent world [cloudId]. Sent on join and on every change. The guest
 * proves which PC it is by signing [challenge] (see [LinkCommand]). [flags] is a list of ids: the player's
 * permissions, [CREATOR] and [CREATOR_KNOWN]; unknown ones are ignored, so later versions can add more.
 */
data class AccessPayload(val cloudId: String, val challenge: String, val flags: Set<String>)
//? if >=1.20.5
    : CustomPacketPayload
{
    val creatorKnown: Boolean get() = CREATOR_KNOWN in flags
    val isCreator: Boolean get() = CREATOR in flags

    fun may(permission: Permission): Boolean = permission.id in flags

    fun write(buf: FriendlyByteBuf) {
        buf.writeUtf(cloudId)
        buf.writeUtf(challenge)
        buf.writeUtf(flags.joinToString(","))
    }

    //? if >=1.20.5
    override fun type() = TYPE

    companion object {
        const val CREATOR = "creator"
        const val CREATOR_KNOWN = "creator_known"

        @JvmField
        val ID = dev.hopline.compat.resourceId("permalan", "access")

        @JvmStatic
        fun read(buf: FriendlyByteBuf) =
            AccessPayload(buf.readUtf(), buf.readUtf(), buf.readUtf().split(',').filter { it.isNotEmpty() }.toSet())

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<AccessPayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, AccessPayload> =
            StreamCodec.of({ buf, p -> p.write(buf) }, ::read)
        //?}
    }
}
