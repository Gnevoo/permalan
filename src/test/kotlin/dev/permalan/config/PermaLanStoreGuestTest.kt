// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.config

import dev.permalan.world.StopPermanence
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PermaLanStoreGuestTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `accountForCloud is null for an unknown cloud`() {
        val store = PermaLanStore(dir)
        assertNull(store.accountForCloud("unknown"))
    }

    @Test
    fun `rememberGuestWorld maps a cloud to a saved account`() {
        val store = PermaLanStore(dir)
        val acc = store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c1", acc.id)
        assertEquals(acc.id, store.accountForCloud("c1"))
    }

    @Test
    fun `rememberGuestWorld ignores a missing account`() {
        val store = PermaLanStore(dir)
        store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c2", "no-such-account")
        assertNull(store.accountForCloud("c2"))
    }

    @Test
    fun `guest world mapping persists across store instances`() {
        val store = PermaLanStore(dir)
        val acc = store.addAccount("dropbox", "key", "tok", "Dropbox")
        store.rememberGuestWorld("c1", acc.id)

        val reopened = PermaLanStore(dir)
        assertEquals(acc.id, reopened.accountForCloud("c1"))
    }

    @Test
    fun `an invite account is not one of the player's own clouds`() {
        val store = PermaLanStore(dir)
        val own = store.addAccount("dropbox", "mine", "tok", "Dropbox")
        val guest = store.addInviteAccount("gdrive", "hostRoot", "hostTok", "Google Drive")
        kotlin.test.assertTrue(guest.fromInvite)
        assertEquals(listOf(own.id), store.ownAccounts().map { it.id })
        assertEquals(2, store.accounts().size)
        // Persisted: a new store instance still sees it as an invite account.
        assertEquals(listOf(own.id), PermaLanStore(dir).ownAccounts().map { it.id })
    }

    @Test
    fun `an invite never downgrades the player's own copy of the same cloud`() {
        val store = PermaLanStore(dir)
        val own = store.addAccount("gdrive", "root", "myTok", "Google Drive")
        val viaInvite = store.addInviteAccount("gdrive", "root", "otherTok", "Google Drive")
        assertEquals(own.id, viaInvite.id)
        kotlin.test.assertFalse(viaInvite.fromInvite)
        assertEquals("myTok", store.account(own.id)!!.refreshToken)
    }

    @Test
    fun `connecting the same cloud yourself makes an invite account your own`() {
        val store = PermaLanStore(dir)
        val guest = store.addInviteAccount("gdrive", "root", "hostTok", "Google Drive")
        val mine = store.addAccount("gdrive", "root", "myTok", "Google Drive")
        assertEquals(guest.id, mine.id)
        kotlin.test.assertFalse(mine.fromInvite)
        assertEquals(1, store.ownAccounts().size)
    }

    @Test
    fun `a folder somebody else shared through Google is not one's own`() {
        val store = PermaLanStore(dir)
        val shared = store.addAccount("gboxes", "m:their-index", "my-token", "Google Drive")
        val mine = store.addAccount("gboxes", "c:my-index", "my-token", "Google Drive")
        assertEquals(false, shared.isOwn)
        assertEquals(true, mine.isOwn)
        assertEquals(listOf(mine.id), store.ownAccounts().map { it.id })
    }

    @Test
    fun `a guest does not become the owner of a world that moves to another cloud`() {
        val store = PermaLanStore(dir)
        val guest = store.addInviteAccount("dropbox", "hostKey", "hostTok", "Dropbox")
        store.rememberGuestWorld("c1", guest.id)
        store.bindRemote("PermaLAN-World-c1", guest.id, "c1")

        store.followMovedWorld("c1", "gdrive", "hostRoot", "hostTok2", "Google Drive")

        val now = store.account(store.accountForCloud("c1")!!)!!
        assertEquals("gdrive", now.provider)
        assertEquals(now.id, store.binding("PermaLAN-World-c1")!!.accountId)
        assertEquals(false, now.isOwn)
        assertEquals(emptyList(), store.ownAccounts())
    }

    @Test
    fun `a world of nobody known that moves is not taken for one's own`() {
        val store = PermaLanStore(dir)
        store.followMovedWorld("c1", "gdrive", "hostRoot", "hostTok", "Google Drive")
        assertEquals(false, store.account(store.accountForCloud("c1")!!)!!.isOwn)
    }

    @Test
    fun `the owner keeps its world when it moves to another cloud`() {
        val store = PermaLanStore(dir)
        val own = store.addAccount("dropbox", "myKey", "myTok", "Dropbox")
        store.bindRemote("World", own.id, "c1")

        store.followMovedWorld("c1", "gdrive", "myRoot", "myTok2", "Google Drive")

        val now = store.account(store.binding("World")!!.accountId)!!
        assertEquals("gdrive", now.provider)
        assertEquals(true, now.isOwn)
    }

    @Test
    fun `whoever created a world can still delete it after it has come back from another host`() {
        val store = PermaLanStore(dir)
        val own = store.addAccount("dropbox", "myKey", "myTok", "Dropbox")
        val cloudId = store.bind("My World", own.id).cloudId!!
        assertEquals(true, store.mayDeleteCloud("My World"))

        // Each time it is a new copy in a folder like those of joined worlds
        var last = "My World"
        for (n in listOf("", "-2", "-3")) {
            val next = StopPermanence.downloadedLevelId("My_World", cloudId) + n
            store.bindRemote(next, own.id, cloudId)
            store.unbind(last)
            last = next
            assertEquals(true, store.mayDeleteCloud(next), next)
        }
        store.followMovedWorld(cloudId, "gdrive", "myRoot", "myTok2", "Google Drive")
        assertEquals(true, store.mayDeleteCloud(last))
    }

    @Test
    fun `a joined world is never one's own to delete, wherever its copy is`() {
        val store = PermaLanStore(dir)
        val cloudId = "0a1b2c3d-1111-2222-3333-444455556666"
        // Saved as one's own, as versions up to 1.3.7 did when a world moved
        val account = store.addAccount("dropbox", "hostKey", "hostTok", "Dropbox")
        val joined = StopPermanence.downloadedLevelId("World", cloudId)
        store.bindRemote(joined, account.id, cloudId)
        assertEquals(false, store.mayDeleteCloud(joined))
        store.bindRemote("$joined-2", account.id, cloudId)
        store.unbind(joined)
        assertEquals(false, store.mayDeleteCloud("$joined-2"))
        assertEquals(false, store.mayDeleteCloud("nothing"))
    }

    @Test
    fun `for worlds noted by older versions the folder tells who created them`() {
        val store = PermaLanStore(dir)
        val own = store.addAccount("dropbox", "myKey", "myTok", "Dropbox")
        val cloudId = store.bind("My World", own.id).cloudId!!
        val joined = StopPermanence.downloadedLevelId("Other", "ffffffff-1111-2222-3333-444455556666")
        store.bindRemote(joined, own.id, "ffffffff-1111-2222-3333-444455556666")
        Files.list(dir.resolve("worlds")).use { files ->
            for (file in files) {
                val old = Files.readString(file).replace(Regex(",\\s*\"createdHere\": (true|false)"), "")
                assertEquals(false, old.contains("createdHere"))
                Files.writeString(file, old)
            }
        }
        assertEquals(true, store.mayDeleteCloud("My World"))
        assertEquals(false, store.mayDeleteCloud(joined))
        // And what it tells is not forgotten when the folder changes
        val back = StopPermanence.downloadedLevelId("My_World", cloudId)
        store.bindRemote(back, own.id, cloudId)
        assertEquals(true, store.mayDeleteCloud(back))
    }
}
