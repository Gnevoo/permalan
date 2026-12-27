// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.client.PermaLanClient
import dev.permalan.world.StopPermanence

/** Which worlds this PC made permanent, as far as its own files tell. */
object Ownership {
    /** Made here and with an account of the player's own: worth being recorded as the creator. Reads files. */
    fun ownsWorld(cloudId: String): Boolean {
        val store = PermaLanClient.store
        val binding = store.bindingForCloud(cloudId) ?: return false
        return StopPermanence.mayDeleteCloud(store.account(binding.accountId), binding.levelId, cloudId)
    }

    /** The same, but once somebody has signed as the world's creator only that PC is. */
    fun mayDeleteCloud(cloudId: String): Boolean {
        val authority = WorldAuthority.local
        return ownsWorld(cloudId) && (authority.current(cloudId) == null || authority.isCreator(cloudId))
    }
}
