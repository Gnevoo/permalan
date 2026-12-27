// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import net.minecraft.world.phys.Vec3

class BetweenTest {
    @Test
    fun `a position survives the way to the next host`() {
        val spot = Between.Spot("ResourceKey[minecraft:dimension / minecraft:overworld]", Vec3(-78.68264015312414, 81.0, 716.25), -170.5f, 12.25f)
        val copy = Between.Spot.decode(spot.encode())
        assertEquals(spot.dimension, copy.dimension)
        assertEquals(spot.pos, copy.pos)
        assertEquals(spot.yaw, copy.yaw)
        assertEquals(spot.pitch, copy.pitch)
    }

    @Test
    fun `what is no position is refused`() {
        assertFails { Between.Spot.decode(Between.Spot("x", Vec3(Double.NaN, 0.0, 0.0), 0f, 0f).encode()) }
        assertFails { Between.Spot.decode(byteArrayOf(1, 2, 3)) }
    }
}
