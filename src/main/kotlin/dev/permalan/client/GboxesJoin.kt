// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.config.CloudAccount
import dev.permalan.invite.Invite

/**
 * Join-side helper for the `gboxes` provider (the world lives in its creator's Google Drive).
 *
 * A friend joins with their OWN Google account, granted per file once through the Google Picker, so
 * a `gboxes` invite never carries a token: before the join can start the player must complete the
 * Picker sign-in once ([GboxesPickerScreen]), which stores their own account.
 */
object GboxesJoin {

    /**
     * The player's own `gboxes` account for the invite's world: same app key and a non-blank
     * refresh token. Null while the player has not signed in with the Picker yet.
     */
    fun accountFor(invite: Invite): CloudAccount? =
        PermaLanClient.store.accounts().firstOrNull {
            it.provider == BoxWorld.PROVIDER && it.appKey == invite.appKey && it.refreshToken.isNotBlank()
        }

    /** True when joining this invite needs the Google Picker sign-in first. */
    fun needsPicker(invite: Invite): Boolean =
        invite.provider == BoxWorld.PROVIDER && accountFor(invite) == null
}
