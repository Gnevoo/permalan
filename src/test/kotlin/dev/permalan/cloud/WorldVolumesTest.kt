// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.cloud

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class WorldVolumesTest {

    private fun json(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    @Test
    fun `encode then parse round-trips a WorldVolumes with two VolumeSpecs`() {
        val original = WorldVolumes(
            volumes = listOf(
                VolumeSpec("v1", "dropbox", "key-1", "token-1", "Dropbox"),
                VolumeSpec("v2", "google", "key-2", "token-2", "Drive"),
            ),
        )
        assertEquals(original, WorldVolumes.parse(WorldVolumes.encode(original)))
    }

    @Test
    fun `parse without minMod uses MIN_MOD`() {
        val parsed = WorldVolumes.parse(json("""{"version":1,"volumes":[]}"""))
        assertEquals(WorldVolumes.MIN_MOD, parsed.minMod)
    }

    @Test
    fun `parse without volumes gives an empty list`() {
        val parsed = WorldVolumes.parse(json("""{"version":1,"minMod":"1.2.0"}"""))
        assertTrue(parsed.volumes.isEmpty())
    }

    @Test
    fun `volume without label gets label equal to provider`() {
        val parsed = WorldVolumes.parse(
            json("""{"version":1,"volumes":[{"id":"v1","provider":"dropbox","appKey":"k","refreshToken":"t"}]}"""),
        )
        assertEquals(1, parsed.volumes.size)
        assertEquals("dropbox", parsed.volumes[0].label)
    }

    @Test
    fun `parse rejects invalid JSON text`() {
        assertThrows<IllegalArgumentException> { WorldVolumes.parse(json("{")) }
    }

    @Test
    fun `parse rejects a volume missing refreshToken`() {
        assertThrows<IllegalArgumentException> {
            WorldVolumes.parse(json("""{"version":1,"volumes":[{"id":"v1","provider":"dropbox","appKey":"k"}]}"""))
        }
    }

    @Test
    fun `parse rejects two volumes with the same id`() {
        assertThrows<IllegalArgumentException> {
            WorldVolumes.parse(
                json(
                    """{"version":1,"volumes":[""" +
                        """{"id":"v1","provider":"dropbox","appKey":"k1","refreshToken":"t1"},""" +
                        """{"id":"v1","provider":"google","appKey":"k2","refreshToken":"t2"}]}""",
                ),
            )
        }
    }

    @Test
    fun `toString hides appKey and refreshToken`() {
        val text = VolumeSpec("v1", "dropbox", "secret-app-key", "secret-refresh-token", "Dropbox").toString()
        assertFalse(text.contains("secret-app-key"))
        assertFalse(text.contains("secret-refresh-token"))
    }
}
