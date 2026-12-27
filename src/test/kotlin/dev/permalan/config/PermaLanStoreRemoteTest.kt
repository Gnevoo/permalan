// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.config

import dev.permalan.invite.Invite
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PermaLanStoreRemoteTest {

    @TempDir
    lateinit var tmp: Path

    @Test
    fun `bindRemote and bindingForCloud persist and find remote cloudId`() {
        val store = PermaLanStore(tmp)
        val cloudA = UUID.randomUUID().toString()
        val cloudB = UUID.randomUUID().toString()
        assertNull(store.bindingForCloud(cloudA))

        val acc = store.addAccount("dropbox", "app-key", "refresh-tok", "Dropbox")
        val bindingA = store.bindRemote("World A", acc.id, cloudA)
        val bindingB = store.bindRemote("World B", acc.id, cloudB)

        assertEquals(cloudA, bindingA.cloudId)
        assertEquals(bindingA, store.binding("World A"))
        assertEquals(bindingA, store.bindingForCloud(cloudA))
        assertEquals(bindingB, store.bindingForCloud(cloudB))
        assertNull(store.bindingForCloud(UUID.randomUUID().toString()))
    }

    @Test
    fun `inviteFor returns Invite for valid binding and null when incomplete`() {
        val store = PermaLanStore(tmp)
        assertNull(store.inviteFor("missing-world", "Missing"))

        val acc = store.addAccount("gscript", "https://script.google.com/macros/s/id/exec", "", "Google Drive")
        val cloudId = UUID.randomUUID().toString()
        store.bindRemote("joined-world", acc.id, cloudId)

        val invite = assertNotNull(store.inviteFor("joined-world", "My Friends World"))
        assertEquals(
            Invite(
                provider = "gscript",
                appKey = "https://script.google.com/macros/s/id/exec",
                refreshToken = "",
                cloudId = cloudId,
                name = "My Friends World",
            ),
            invite,
        )

        // Binding referencing a nonexistent account yields null
        store.bindRemote("orphan-world", "no-such-account", UUID.randomUUID().toString())
        assertNull(store.inviteFor("orphan-world", "Orphan"))
    }
}
