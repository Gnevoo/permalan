// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mods

import dev.hopline.mods.SharedMod
import dev.hopline.mods.SharedModList
import dev.permalan.cloud.LocalFolderBackend
import dev.permalan.cloud.StorageBackend
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Everybody signs with their name, and [managers] are the ones whose signature counts. */
internal class NamesAuthority(private val self: String, private val managers: Set<String>, private val creator: Boolean = true) : ModListAuthority {
    override fun hasCreator(backend: StorageBackend, cloudId: String) = creator
    override fun canManageMods(backend: StorageBackend, cloudId: String) = creator && self in managers
    override fun sign(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray) =
        if (canManageMods(backend, cloudId)) ModListSignature(self, digest(self, cloudId, purpose, bytes)) else null

    override fun verify(backend: StorageBackend, cloudId: String, purpose: String, bytes: ByteArray, signature: ModListSignature) =
        creator && signature.key in managers && signature.signature == digest(signature.key, cloudId, purpose, bytes)

    private fun digest(who: String, cloudId: String, purpose: String, bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest("$who/$cloudId/$purpose/".toByteArray() + bytes).joinToString("") { "%02x".format(it) }
}

class WorldModsTest {

    @TempDir
    lateinit var tmp: Path

    private val cloudId = "world-files"
    private val path = "worlds/$cloudId/modsync.json"
    private val local by lazy { LocalFolderBackend(tmp.resolve("cloud")) }

    /** Small blobs, so that a mod spans several. */
    private val backend: StorageBackend by lazy { object : StorageBackend by local { override val maxBlobBytes = 1000L } }

    private fun mods(who: String, managers: Set<String> = setOf("ana"), id: String = cloudId) =
        WorldMods(backend, id, tmp.resolve("$who.json"), NamesAuthority(who, managers))

    private fun mod(id: String, bytes: ByteArray = id.toByteArray()): Pair<SharedMod, Path> {
        val file = Files.write(Files.createDirectories(tmp.resolve("jars")).resolve("$id.jar"), bytes)
        fun hash(name: String) = MessageDigest.getInstance(name).digest(bytes).joinToString("") { "%02x".format(it) }
        return SharedMod(listOf(id), id, "1", "$id.jar", bytes.size.toLong(), hash("SHA-512"), hash("SHA-1")) to file
    }

    private fun list(vararg mods: SharedMod) = SharedModList("1.21.1", "fabric", "0.16", mods.toList())

    private fun blobs() = backend.list("worlds/$cloudId/modfiles/").map { it.path.substringAfterLast('/') }.toSet()

    private fun put(bytes: ByteArray) {
        backend.writeIfMatch(path, bytes, backend.readSmall(path)?.etag)
    }

    @Test
    fun `a friend reads the list of somebody who may manage the mods`() {
        val published = assertNotNull(mods("ana").publish(list(mod("a").first)))
        assertEquals(1, published.revision)
        assertEquals(published, mods("ben").read())
        assertEquals(1, assertNotNull(mods("ana").publish(list(mod("a").first))).revision)
        assertEquals(2, assertNotNull(mods("ana").publish(list(mod("b").first))).revision)
    }

    @Test
    fun `without permission nothing is published or stored`() {
        mods("ana").publish(list(mod("a").first))
        val (extra, file) = mod("extra")
        assertNull(mods("ben").publish(list(extra)))
        assertNull(mods("ben").store(list(extra), listOf(extra to file)))
        mods("ben").remove(setOf("a"))
        assertEquals(listOf("a"), assertNotNull(mods("ben").read()).list.mods.map { it.id })
        assertEquals(emptySet(), blobs())
    }

    @Test
    fun `a list signed by somebody who may not is ignored`() {
        mods("ben", managers = setOf("ben")).publish(list(mod("extra").first))
        assertNull(mods("ana").read())
        assertNotNull(mods("ana").publish(list(mod("a").first)))
        assertEquals("a", assertNotNull(mods("cris").read()).list.mods.single().id)
    }

    @Test
    fun `an edited list or the one of another world is ignored`() {
        mods("ana").publish(list(mod("a").first))
        val good = String(backend.readSmall(path)!!.bytes)
        val body = Regex("\"body\":\"([^\"]+)\"").find(good)!!.groupValues[1]
        val edited = String(java.util.Base64.getDecoder().decode(body)).replace("a.jar", "b.jar")
        put(good.replace(body, java.util.Base64.getEncoder().encodeToString(edited.toByteArray())).toByteArray())
        assertNull(mods("ben").read())

        mods("ana", id = "other").publish(list(mod("a").first))
        put(backend.readSmall("worlds/other/modsync.json")!!.bytes)
        assertNull(mods("ben").read())
        put("not json".toByteArray())
        assertNull(mods("ben").read())
    }

    @Test
    fun `an old list cannot be brought back to somebody who saw a newer one`() {
        mods("ana").publish(list(mod("a").first))
        val old = backend.readSmall(path)!!.bytes
        mods("ana").publish(list(mod("b").first))
        assertNotNull(mods("ben").read())
        put(old)
        assertNull(mods("ben").read())
        assertEquals(3, assertNotNull(mods("ana").publish(list(mod("c").first))).revision)
    }

    @Test
    fun `stored mods come back byte by byte and unused files are deleted`() {
        val files = listOf(300, 2500, 1, 1700).mapIndexed { i, size -> mod("m$i", Random(i).nextBytes(size)) }
        val sent = AtomicLong()
        val all = list(*files.map { it.first }.toTypedArray())
        assertNotNull(mods("ana").store(all, files) { sent.set(it) })
        assertEquals(4501, sent.get())
        assertEquals(5, blobs().size)

        val friend = mods("ben")
        val published = assertNotNull(friend.read())
        val source = friend.source(published)
        for ((mod, file) in files) {
            assertTrue(source.has(mod))
            assertContentEquals(Files.readAllBytes(file), source.open(mod).use { it.readBytes() })
        }
        assertFalse(source.has(mod("other").first))

        // Another mod changes: the stored ones stay.
        val more = assertNotNull(mods("ana").publish(all.copy(mods = all.mods + mod("z").first)))
        assertEquals(published.stored, more.stored)
        assertEquals(5, blobs().size)

        // None of the stored ones is in the world any more.
        mods("ana").publish(list(mod("z").first))
        assertEquals(emptySet(), blobs())
    }

    @Test
    fun `the creator's permissions decide whose list counts`() {
        fun player(name: String) = dev.permalan.access.WorldAuthority(tmp.resolve("config-$name"))
        fun modsOf(name: String, authority: dev.permalan.access.WorldAuthority) =
            WorldMods(backend, cloudId, tmp.resolve("$name.json"), dev.permalan.access.ModPermissions { authority })
        val ana = player("ana")
        val ben = player("ben")
        val everybody = dev.permalan.access.ModPermissions { ben }
        assertFalse(everybody.hasCreator(backend, cloudId))
        assertNull(modsOf("ana", ana).publish(list(mod("a").first)), "nobody is known to have created the world")

        ana.claim(backend, cloudId, java.util.UUID.randomUUID(), "Ana")
        assertNotNull(modsOf("ana", ana).publish(list(mod("a").first)))
        assertEquals("a", assertNotNull(modsOf("ben", ben).read()).list.mods.single().id)
        assertNull(modsOf("ben", ben).publish(list(mod("extra").first)))

        val benId = java.util.UUID.randomUUID()
        ana.edit(backend, cloudId) {
            it.copy(members = listOf(dev.permalan.access.Member(benId, "Ben", setOf(dev.permalan.access.Permission.MODS), ben.ownKey)))
        }
        assertNotNull(modsOf("ben", ben).publish(list(mod("extra").first)))
        assertEquals("extra", assertNotNull(modsOf("ana", ana).read()).list.mods.single().id)

        ana.edit(backend, cloudId) { it.copy(members = emptyList()) }
        assertNull(modsOf("ana", ana).read(), "the permission was taken away")
    }

    @Test
    fun `removing mods from the world takes them out of the list`() {
        mods("ana").remove(setOf("a"))
        assertNull(backend.readSmall(path))
        mods("ana").publish(list(mod("a").first, mod("b").first))
        mods("ana").remove(setOf("a"))
        assertEquals(listOf("b"), assertNotNull(mods("ben").read()).list.mods.map { it.id })
    }
}
