// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud.gboxes

import dev.permalan.cloud.Quota
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BoxWorldTest {

    /** Minimal in-file fake of [BoxFiles]: stores contents in a map, hands out regex-valid Drive ids. */
    private class FakeBoxFiles : BoxFiles {
        val files = LinkedHashMap<String, Pair<ByteArray, String>>() // id -> (bytes, version)
        val folderNames = mutableListOf<String>()
        val anyoneReaderIds = mutableListOf<String>()
        private var counter = 0

        private fun newId(): String = "fid" + (counter++).toString().padStart(10, '0')

        override fun meta(id: String): BoxMeta? =
            files[id]?.let { BoxMeta(id, it.second, it.first.size.toLong(), null) }

        override fun read(id: String): Pair<ByteArray, String>? = files[id]

        override fun readRange(id: String, offset: Long, length: Int): ByteArray =
            throw UnsupportedOperationException("not needed by BoxWorld")

        override fun download(id: String, target: Path) = throw UnsupportedOperationException("not needed by BoxWorld")

        override fun overwrite(id: String, bytes: ByteArray): String {
            files[id] = bytes to (files[id]?.second ?: "1")
            return files[id]!!.second
        }

        override fun overwriteFile(id: String, file: Path, progress: (Long) -> Unit): String =
            throw UnsupportedOperationException("not needed by BoxWorld")

        override fun casById(id: String, bytes: ByteArray, expectedVersion: String): BoxCas =
            throw UnsupportedOperationException("not needed by BoxWorld")

        override fun createFolder(name: String): String {
            folderNames.add(name)
            return newId()
        }

        override fun createFile(parentId: String, name: String, bytes: ByteArray): String {
            val id = newId()
            files[id] = bytes to "1"
            return id
        }

        override fun setAnyoneReader(id: String) {
            anyoneReaderIds.add(id)
        }

        override fun share(fileId: String, email: String): String = throw UnsupportedOperationException("not needed by BoxWorld")

        override fun listPermissions(fileId: String): List<Pair<String, String>> =
            throw UnsupportedOperationException("not needed by BoxWorld")

        override fun removePermission(fileId: String, permissionId: String) =
            throw UnsupportedOperationException("not needed by BoxWorld")

        override fun quota(): Quota = throw UnsupportedOperationException("not needed by BoxWorld")

        override fun serverTimeMillis(): Long = throw UnsupportedOperationException("not needed by BoxWorld")

        override fun trash(id: String) = throw UnsupportedOperationException("not needed by BoxWorld")
    }

    @Test
    fun `create makes folder, dir, pool boxes and a link-shared index`() {
        val files = FakeBoxFiles()
        val progressCalls = mutableListOf<Pair<Int, Int>>()
        val indexId = BoxWorld.create(
            files = files,
            worldName = "Survival",
            pool = 4,
            progress = { done, total -> progressCalls.add(done to total) },
        )

        assertEquals(1, files.folderNames.size)
        assertEquals("PermaLAN - Survival", files.folderNames[0])
        // dir + 4 boxes + index
        assertEquals(6, files.files.size)

        val loaded = BoxWorld.loadIndex(files, BoxWorld.creatorKey(indexId))
        val createdIds = files.files.keys.toList()
        assertEquals(loaded.dir, createdIds[0])
        assertEquals(4, loaded.boxes.size)
        assertEquals(loaded.boxes, createdIds.subList(1, 5))
        assertEquals(indexId, createdIds[5])
        assertTrue(files.anyoneReaderIds.contains(indexId))
        assertEquals(listOf(1 to 4, 2 to 4, 3 to 4, 4 to 4), progressCalls)
    }

    @Test
    fun `loaded index matches created ids`() {
        val files = FakeBoxFiles()
        val indexId = BoxWorld.create(files, "World", pool = 3)
        val index = BoxWorld.loadIndex(files, BoxWorld.creatorKey(indexId))

        val createdIds = files.files.keys.toList()
        assertEquals(index.dir, createdIds[0])
        assertEquals(index.boxes, createdIds.subList(1, 4))
        assertEquals(indexId, createdIds[4])
        assertEquals(1, index.v)
        assertEquals(3, index.boxes.size)
        // The index itself is the only link-shared file.
        assertEquals(listOf(indexId), files.anyoneReaderIds)
    }

    @Test
    fun `key helpers round trip`() {
        val indexId = "abc1234567-XYZ_-"
        assertEquals("c:$indexId", BoxWorld.creatorKey(indexId))
        assertEquals("m:$indexId", BoxWorld.memberKey(indexId))
        assertEquals(indexId, BoxWorld.indexIdOf(BoxWorld.creatorKey(indexId)))
        assertEquals(indexId, BoxWorld.indexIdOf(BoxWorld.memberKey(indexId)))
        assertTrue(BoxWorld.isCreatorKey(BoxWorld.creatorKey(indexId)))
        assertFalse(BoxWorld.isCreatorKey(BoxWorld.memberKey(indexId)))
        assertFalse(BoxWorld.isCreatorKey(indexId))
        assertFailsWith<IllegalArgumentException> { BoxWorld.indexIdOf(indexId) }
        assertFailsWith<IllegalArgumentException> { BoxWorld.indexIdOf("x:$indexId") }
    }
}
