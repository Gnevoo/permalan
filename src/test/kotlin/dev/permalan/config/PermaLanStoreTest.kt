// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.config

import kotlin.io.path.writeText
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PermaLanStoreTest {

    @field:TempDir
    lateinit var root: Path

    @Test
    fun accountRoundTrip() {
        val store = PermaLanStore(root)
        assertEquals(emptyList(), store.accounts())

        val added = store.addAccount("dropbox", "abcdefghij12345", "tok-1", "Dropbox")
        val listed = store.accounts()
        assertEquals(listOf(added), listed)
        assertEquals(added, store.account(added.id))
        assertNull(store.account("missing-id"))

        val reloaded = PermaLanStore(root)
        assertEquals(listOf(added), reloaded.accounts())
        assertEquals(added, reloaded.account(added.id))
    }

    @Test
    fun addAccountSameAppKeyReplacesTokenAndKeepsId() {
        val store = PermaLanStore(root)
        val first = store.addAccount("dropbox", "abcdefghij12345", "tok-1", "Dropbox")
        val second = store.addAccount("dropbox", "abcdefghij12345", "tok-2", "Dropbox Work")

        assertEquals(first.id, second.id)
        assertEquals("tok-2", second.refreshToken)
        assertEquals("Dropbox Work", second.label)
        assertEquals(listOf(second), store.accounts())
    }

    @Test
    fun bindBindingAndUnbind() {
        val store = PermaLanStore(root)
        assertNull(store.binding("MyWorld"))

        val created = store.bind("MyWorld", "acc-123")
        assertEquals("MyWorld", created.levelId)
        assertEquals("acc-123", created.accountId)

        val loaded = store.binding("MyWorld")
        assertNotNull(loaded)
        assertEquals(created, loaded)

        assertTrue(store.unbind("MyWorld"))
        assertNull(store.binding("MyWorld"))
        assertFalse(store.unbind("MyWorld"))
    }

    @Test
    fun distinctLevelIdsDoNotCollide() {
        val store = PermaLanStore(root)
        store.bind("Mundo nuevo", "acc-1")
        store.bind("Mundo/nuevo", "acc-2")

        val b1 = store.binding("Mundo nuevo")
        val b2 = store.binding("Mundo/nuevo")
        assertNotNull(b1)
        assertNotNull(b2)
        assertEquals("acc-1", b1.accountId)
        assertEquals("acc-2", b2.accountId)

        val worldFiles = Files.list(root.resolve("worlds")).use { it.collect(Collectors.toList()) }
        assertEquals(2, worldFiles.size)
        assertNotEquals(worldFiles[0].fileName, worldFiles[1].fileName)
    }

    @Test
    fun corruptAccountsJsonReturnsEmptyList() {
        root.resolve("accounts.json").writeText("{not valid json")
        val store = PermaLanStore(root)
        assertEquals(emptyList(), store.accounts())
    }

    @Test
    fun ensureCloudIdAssignsAndPersistsForLegacyBinding() {
        val store = PermaLanStore(root)
        assertNull(store.ensureCloudId("MissingWorld"))

        val bound = store.bind("FreshWorld", "acc-1")
        assertNotNull(bound.cloudId)
        assertEquals(bound, store.ensureCloudId("FreshWorld"))

        // Write a legacy binding without cloudId
        val worldsDir = root.resolve("worlds")
        val existingFile = Files.list(worldsDir).use { it.findFirst().get() }
        existingFile.writeText("""{"levelId":"FreshWorld","accountId":"acc-1","enabledAt":12345}""")
        val legacy = store.binding("FreshWorld")
        assertNotNull(legacy)
        assertNull(legacy.cloudId)

        val upgraded = store.ensureCloudId("FreshWorld")
        assertNotNull(upgraded)
        assertNotNull(upgraded.cloudId)
        assertEquals(upgraded, store.binding("FreshWorld"))
        assertEquals(upgraded, store.ensureCloudId("FreshWorld"))
    }

    @Test
    fun removeAccountDeletesOnlyThatAccount() {
        val store = PermaLanStore(root)
        val keep = store.addAccount("dropbox", "key-a", "tok-a", "Dropbox")
        val drop = store.addAccount("gdrive", "root-x", "tok-x", "Google Drive")

        assertFalse(store.removeAccount("missing-id"))
        assertEquals(listOf(keep, drop), store.accounts())

        assertTrue(store.removeAccount(drop.id))
        assertEquals(listOf(keep), store.accounts())
        assertNull(store.account(drop.id))
        assertEquals(listOf(keep), PermaLanStore(root).accounts())
        assertFalse(store.removeAccount(drop.id))

        assertTrue(store.removeAccount(keep.id))
        assertEquals(emptyList(), PermaLanStore(root).accounts())
    }

    @Test
    fun worldsUsingCountsBindingsPerAccount() {
        val store = PermaLanStore(root)
        assertEquals(0, store.worldsUsing("acc-1"))

        store.bind("World A", "acc-1")
        store.bind("World B", "acc-1")
        store.bindRemote("World C", "acc-2", "cloud-3")
        store.bind("World D", "acc-2")

        assertEquals(2, store.worldsUsing("acc-1"))
        assertEquals(2, store.worldsUsing("acc-2"))
        assertEquals(0, store.worldsUsing("acc-3"))

        assertTrue(store.unbind("World A"))
        assertEquals(1, store.worldsUsing("acc-1"))

        // Corrupt binding files are skipped, not counted.
        root.resolve("worlds").resolve("broken.json").writeText("{not valid json")
        assertEquals(1, store.worldsUsing("acc-1"))
        assertEquals(2, store.worldsUsing("acc-2"))
    }

    @Test
    fun `localLevelForCloud finds the bound world folder only when it exists (B48)`() {
        val store = PermaLanStore(root.resolve("store"))
        val saves = Files.createDirectories(root.resolve("saves"))
        store.bindRemote("My World", "acc-1", "cloud-1")
        assertNull(store.localLevelForCloud("cloud-1", saves), "no folder yet")
        Files.createDirectories(saves.resolve("My World"))
        assertEquals("My World", store.localLevelForCloud("cloud-1", saves))
        assertNull(store.localLevelForCloud("cloud-other", saves))
        store.bindRemote("../escape", "acc-1", "cloud-2")
        Files.createDirectories(root.resolve("escape"))
        assertNull(store.localLevelForCloud("cloud-2", saves), "never leaves the saves folder")
    }
}
