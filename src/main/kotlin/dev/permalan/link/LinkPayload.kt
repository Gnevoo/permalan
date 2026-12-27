// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.link

import net.minecraft.network.FriendlyByteBuf
//? if >=1.20.5 {
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?}

/**
 * Raw binary message carried over the PermaLAN link channel (`permalan:link`, see [Link]).
 * Wire format: the bytes alone, prefixed by their VarInt length.
 */
class LinkPayload(@JvmField val data: ByteArray)
//? if >=1.20.5
    : CustomPacketPayload
{
    fun write(buf: FriendlyByteBuf) {
        buf.writeByteArray(data)
    }

    //? if >=1.20.5
    override fun type() = TYPE

    companion object {
        /**
         * Largest message accepted in either direction. A client → server packet may not exceed
         * 32767 bytes, so this leaves room for the payload id and the VarInt length.
         */
        const val MAX_BYTES = 30_000

        @JvmField
        val ID = dev.hopline.compat.resourceId("permalan", "link")

        @JvmStatic
        fun read(buf: FriendlyByteBuf): LinkPayload {
            // readByteArray throws (DecoderException) when the announced length exceeds maxLength.
            return LinkPayload(buf.readByteArray(MAX_BYTES))
        }

        //? if >=1.20.5 {
        @JvmField
        val TYPE = CustomPacketPayload.Type<LinkPayload>(ID)

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, LinkPayload> =
            StreamCodec.of({ buf, p -> p.write(buf) }, ::read)
        //?}
    }
}
