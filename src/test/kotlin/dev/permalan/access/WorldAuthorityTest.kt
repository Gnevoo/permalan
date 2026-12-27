// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.cloud.CasResult
import dev.permalan.cloud.LocalFolderBackend
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorldAuthorityTest {
    @TempDir
    lateinit var tmp: Path

    private val world = "0b8f7c1e-5a54-4d6e-9a55-3f1f6e0f1c11"
    private val alex = UUID.fromString("11111111-1111-3111-8111-111111111111")
    private val bea = UUID.fromString("22222222-2222-3222-8222-222222222222")
    private lateinit var cloud: LocalFolderBackend
    private lateinit var creator: WorldAuthority
    private lateinit var friend: WorldAuthority

    @BeforeEach
    fun setUp() {
        cloud = LocalFolderBackend(tmp.resolve("cloud"))
        creator = WorldAuthority(tmp.resolve("creator"))
        friend = WorldAuthority(tmp.resolve("friend"))
    }

    private fun stored() = cloud.readSmall(PermissionsFile.path(world))
    private fun put(bytes: ByteArray) =
        assertTrue(cloud.writeIfMatch(PermissionsFile.path(world), bytes, stored()?.etag) is CasResult.Ok)

    private fun enterBoth() {
        creator.enter(cloud, world, alex, "Alex", owns = true)
        friend.enter(cloud, world, bea, "Bea", owns = false)
    }

    private fun grant(vararg permissions: Permission) =
        creator.edit(cloud, world) { it.with(Member(bea, "Bea", permissions.toSet(), PlayerKeys.read(cloud, world)[bea])) }

    @Test
    fun `only the PC that owns the world becomes its creator`() {
        assertNull(friend.enter(cloud, world, bea, "Bea", owns = false))
        assertFalse(friend.hasCreator(world))

        assertEquals("Alex", creator.enter(cloud, world, alex, "Alex", owns = true)!!.creator.name)

        assertTrue(creator.isCreator(world))
        assertEquals(alex, friend.enter(cloud, world, bea, "Bea", owns = true)!!.creator.uuid)
        assertFalse(friend.isCreator(world))
        assertTrue(friend.hasCreator(world))
    }

    @Test
    fun `the key is the same the next time the game starts`() {
        enterBoth()
        val again = WorldAuthority(tmp.resolve("creator"))
        assertEquals(creator.ownKey, again.ownKey)
        assertTrue(again.isCreator(world))
    }

    @Test
    fun `the creator gives and takes permissions, and nobody else can`() {
        enterBoth()
        grant(Permission.MENU, Permission.SKIN)

        val seen = friend.refresh(cloud, world)!!
        assertTrue(seen.may(Permission.MENU, bea, friend.ownKey))
        assertFalse(seen.may(Permission.COMMANDS, bea, friend.ownKey))
        assertThrows<IllegalStateException> { friend.edit(cloud, world) { it.with(Member(bea, "Bea", Permission.values().toSet())) } }

        grant()
        assertEquals(emptyList(), friend.refresh(cloud, world)!!.members)
    }

    @Test
    fun `a member whose key is known has to prove it, unless Mojang did`() {
        enterBoth()
        val permissions = grant(Permission.COMMANDS)
        assertFalse(permissions.may(Permission.COMMANDS, bea, provenKey = null))
        assertFalse(permissions.may(Permission.COMMANDS, bea, provenKey = "another"))
        assertTrue(permissions.may(Permission.COMMANDS, bea, provenKey = null, authenticated = true))
        // The creator's name alone gives nothing either.
        assertFalse(permissions.may(Permission.MENU, alex, provenKey = null))
        assertTrue(permissions.may(Permission.MENU, bea, provenKey = creator.ownKey))
    }

    @Test
    fun `a member without a key gets the one it leaves when it enters`() {
        creator.enter(cloud, world, alex, "Alex", owns = true)
        creator.edit(cloud, world) { it.with(Member(bea, "Bea", setOf(Permission.MODS))) }
        assertTrue(creator.current(world)!!.may(Permission.MODS, bea, null))

        friend.enter(cloud, world, bea, "Bea", owns = false)
        assertFalse(friend.canManageMods(world))
        creator.enter(cloud, world, alex, "Alex", owns = true)
        friend.refresh(cloud, world)

        assertEquals(friend.ownKey, creator.current(world)!!.member(bea)!!.key)
        assertTrue(friend.canManageMods(world))
    }

    @Test
    fun `a file signed by somebody else is not believed and the creator puts its own back`() {
        enterBoth()
        val intruder = SigningKey.generate()
        put(PermissionsFile.encode(WorldPermissions(world, 99, Creator(bea, "Bea", intruder.public)), intruder))

        assertEquals("Alex", friend.refresh(cloud, world)!!.creator.name)
        assertEquals("Alex", creator.refresh(cloud, world)!!.creator.name)
        assertEquals("Alex", PermissionsFile.decode(stored()!!.bytes, world)!!.creator.name)
    }

    @Test
    fun `an old copy, a damaged file or no file leave the last good permissions`() {
        enterBoth()
        val old = stored()!!.bytes
        grant(Permission.MENU)
        friend.refresh(cloud, world)

        put(old)
        assertEquals(1, friend.refresh(cloud, world)!!.members.size)
        put("not json".toByteArray())
        assertEquals(1, friend.refresh(cloud, world)!!.members.size)
        cloud.delete(PermissionsFile.path(world))
        assertEquals(1, friend.refresh(cloud, world)!!.members.size)

        assertEquals(1, creator.refresh(cloud, world)!!.members.size)
        assertEquals(1, PermissionsFile.decode(stored()!!.bytes, world)!!.members.size)
    }

    @Test
    fun `the permissions of one world are not worth in another`() {
        enterBoth()
        assertNull(PermissionsFile.decode(stored()!!.bytes, "another-world"))
    }

    @Test
    fun `the key in the invite wins over a file planted before`() {
        val intruder = WorldAuthority(tmp.resolve("intruder"))
        intruder.enter(cloud, world, bea, "Bea", owns = true)
        friend.learnCreatorKey(world, creator.ownKey)
        assertNull(friend.refresh(cloud, world))
        assertTrue(friend.hasCreator(world))
    }

    @Test
    fun `a creator without its key takes the world back and the others believe it when they say so`() {
        enterBoth()
        grant(Permission.MENU)
        val newPc = WorldAuthority(tmp.resolve("new"))

        assertFalse(newPc.claim(cloud, world, alex, "Alex")!!.isCreator(newPc.ownKey))
        assertTrue(newPc.claim(cloud, world, alex, "Alex", replace = true)!!.isCreator(newPc.ownKey))
        assertEquals(1, newPc.current(world)!!.members.size)

        assertTrue(friend.refresh(cloud, world)!!.isCreator(creator.ownKey))
        friend.forget(world)
        assertTrue(friend.refresh(cloud, world)!!.isCreator(newPc.ownKey))
    }

    @Test
    fun `only who may change the mods signs for them`() {
        enterBoth()
        val list = "a@1\nb@2".toByteArray()
        friend.refresh(cloud, world)
        assertNull(friend.sign(world, "mods", list))
        val signed = assertNotNull(creator.sign(world, "mods", list))
        assertTrue(friend.verify(world, "mods", list, signed.key, signed.signature))
        assertFalse(friend.verify(world, "mods", "c@1".toByteArray(), signed.key, signed.signature))
        assertFalse(friend.verify(world, "other", list, signed.key, signed.signature))

        grant(Permission.MODS)
        friend.refresh(cloud, world)
        val byFriend = assertNotNull(friend.sign(world, "mods", list))
        assertTrue(creator.verify(world, "mods", list, byFriend.key, byFriend.signature))
        grant()
        assertFalse(creator.verify(world, "mods", list, byFriend.key, byFriend.signature))
    }

    @Test
    fun `a player proves its key with the challenge of that moment`() {
        val proof = friend.prove(world, "one")
        assertTrue(WorldAuthority.proves(world, "one", friend.ownKey, proof))
        assertFalse(WorldAuthority.proves(world, "two", friend.ownKey, proof))
        assertFalse(WorldAuthority.proves(world, "one", creator.ownKey, proof))
        assertFalse(WorldAuthority.proves(world, "one", "rubbish", proof))
        // Before Minecraft 1.19 it goes through the chat, which takes 256 characters.
        assertTrue(LinkCommand.proof(friend.ownKey, proof).length < 256)
    }
}
