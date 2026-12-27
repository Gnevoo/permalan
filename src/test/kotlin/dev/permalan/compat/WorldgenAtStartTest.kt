// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorldgenAtStartTest {
    @Test
    fun `those that build the land are known by their names`() {
        for (owner in listOf(
            "terrablender.handler.InitializationHandler",
            "vectorwing.farmersdelight.common.world.VillageStructures",
            "com.teamabnormals.blueprint.core.util.DataUtil",
            "com.example.levelgen.PoolAdditions",
            "com.example.world.gen.Ores",
        )) assertTrue(WorldgenAtStart.concerns(owner), owner)
    }

    @Test
    fun `those that keep the data of a world being played are left alone`() {
        for (owner in listOf(
            "dev.ftb.mods.ftbchunks.FTBChunks",
            "com.example.claims.ClaimManager",
            "com.example.economy.ServerEvents",
        )) assertFalse(WorldgenAtStart.concerns(owner), owner)
    }
}
