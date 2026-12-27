// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import dev.hopline.compat.overlayMessage
import dev.permalan.PermaLan
import dev.permalan.replica.ByteIn
import dev.permalan.replica.ByteOut
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3

/**
 * The old host has stopped the world and the next one is not there yet. The players see it standing still and can walk
 * in it; where they walked to is taken along. What they would do to the world now would be lost, so they cannot.
 */
object Between {
    /** Nobody gets further than this in the time a handoff may take. */
    private const val FURTHEST = 300.0
    private const val NOTICE_TICKS = 20
    private const val LONGEST_MILLIS = 90_000L
    private const val PLACE_MILLIS = 30_000L

    class Spot(val dimension: String, val pos: Vec3, val yaw: Float, val pitch: Float) {
        fun encode(): ByteArray = ByteOut().utf(dimension)
            .long8(pos.x.toRawBits()).long8(pos.y.toRawBits()).long8(pos.z.toRawBits())
            .long8(yaw.toDouble().toRawBits()).long8(pitch.toDouble().toRawBits()).toByteArray()

        companion object {
            fun decode(body: ByteArray): Spot = ByteIn(body).run {
                val dimension = utf()
                val v = DoubleArray(5) { Double.fromBits(long8()) }
                require(v.all { it.isFinite() }) { "not a position" }
                Spot(dimension, Vec3(v[0], v[1], v[2]), v[3].toFloat(), v[4].toFloat())
            }
        }
    }

    @Volatile
    private var since = 0L
    private var ticks = 0
    private var notice: Component = Component.empty()

    /** Where the player was when they left the old host. */
    private var spot: Spot? = null
    private var spotAt = 0L

    /** From when to when guests may say where they were: after this player has opened a world that was passed on. */
    @Volatile
    private var openedAt = 0L

    @JvmStatic
    val isOn: Boolean get() = since != 0L

    fun register() {
        LinkRouter.onHost(LinkMessages.HOLD) { body ->
            if (body.firstOrNull()?.toInt() == 1) begin() else end()
        }
        LinkRouter.onGuest(LinkMessages.SPOT) { player, body ->
            if (openedAt != 0L && System.currentTimeMillis() - openedAt < 2 * LONGEST_MILLIS) place(player, Spot.decode(body))
        }
    }

    fun begin(why: Component = Component.translatable("permalan.handoff.between")) {
        notice = why
        ticks = 0
        since = System.currentTimeMillis()
    }

    fun end() {
        since = 0L
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        val s = spot
        if (s != null && mc.level != null && mc.player != null) {
            if (System.currentTimeMillis() - spotAt > PLACE_MILLIS || sendSpot(mc, s)) spot = null
        }
        if (!isOn) return
        if (mc.level == null || mc.isLocalServer || System.currentTimeMillis() - since > LONGEST_MILLIS && !HostLoss.isWaiting && !FastRejoin.moving) return end()
        if (ticks++ % NOTICE_TICKS == 0) mc.overlayMessage(notice, false)
    }

    private fun sendSpot(mc: Minecraft, spot: Spot): Boolean {
        val server = mc.singleplayerServer ?: return dev.permalan.link.Link.toHost(LinkMessages.frame(LinkMessages.SPOT, spot.encode()))
        val id = mc.player?.uuid ?: return false
        openedAt = System.currentTimeMillis()
        server.execute { server.playerList.getPlayer(id)?.let { place(it, spot) } }
        return true
    }

    /** Client thread, right before leaving the old host. */
    fun leaving(mc: Minecraft) {
        val player = mc.player
        spot = if (isOn && player != null && !player.isPassenger) {
            Spot(player.level().dimension().toString(), player.position(), player.yRot, player.xRot)
        } else {
            null
        }
        spotAt = System.currentTimeMillis()
        end()
    }

    /** Server thread. The world is as it was when it stopped, so the way there was free. */
    private fun place(player: ServerPlayer, spot: Spot) {
        val from = player.position()
        val far = from.distanceTo(spot.pos)
        if (player.level().dimension().toString() != spot.dimension || far > FURTHEST || player.isPassenger || !player.isAlive) return
        player.connection.teleport(spot.pos.x, spot.pos.y, spot.pos.z, spot.yaw, spot.pitch)
        PermaLan.LOG.info("Handoff: {} walked {} blocks between the two hosts", player.gameProfile.name, far.toInt())
    }
}
