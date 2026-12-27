// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.invite

import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InviteCodecTest {

    private val validUuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000").toString()

    @Test
    fun `round trip dropbox and gscript invites`() {
        val dropbox = Invite(
            provider = "dropbox",
            appKey = "app-key-123",
            refreshToken = "refresh-tok-xyz",
            cloudId = validUuid,
            name = "Survival World",
        )
        val encodedDropbox = InviteCodec.encode(dropbox)
        assertTrue(encodedDropbox.startsWith(InviteCodec.PREFIX))
        assertEquals(dropbox, InviteCodec.decode(encodedDropbox))

        val gscript = Invite(
            provider = "gscript",
            appKey = "https://script.google.com/macros/s/abc/exec",
            refreshToken = "",
            cloudId = validUuid.uppercase(),
            name = "Friends Realm",
        )
        val encodedGscript = InviteCodec.encode(gscript)
        assertEquals(gscript, InviteCodec.decode(encodedGscript))
    }

    @Test
    fun `round trip gdrive invite and require its refresh token`() {
        val gdrive = Invite(
            provider = "gdrive",
            appKey = "1AbCdEfGhIjKlMnOpQrStUvWxYz-root-folder",
            refreshToken = "1//refresh-tok-gdrive",
            cloudId = validUuid,
            name = "Drive World",
        )
        val encoded = InviteCodec.encode(gdrive)
        assertTrue(encoded.startsWith(InviteCodec.PREFIX))
        assertEquals(gdrive, InviteCodec.decode(encoded))

        val blankToken = Invite("gdrive", "root-folder", "   ", validUuid, "Drive World")
        assertNull(InviteCodec.decode(InviteCodec.encode(blankToken)))
        val missingToken = Invite("gdrive", "root-folder", "", validUuid, "Drive World")
        assertNull(InviteCodec.decode(InviteCodec.encode(missingToken)))
    }

    @Test
    fun `gboxes invite needs no token and rejects the creator key`() {
        val gboxes = Invite(
            provider = "gboxes",
            appKey = "m:index-1a2B3c4D5e",
            refreshToken = "",
            cloudId = validUuid,
            name = "Boxes World",
        )
        val encoded = InviteCodec.encode(gboxes)
        assertTrue(encoded.startsWith(InviteCodec.PREFIX))
        assertEquals(gboxes, InviteCodec.decode(encoded))

        // An invite never carries the creator key ("c:"): it is the world owner's own credential.
        val creatorKey = Invite("gboxes", "c:index-1a2B3c4D5e", "", validUuid, "Boxes World")
        assertNull(InviteCodec.decode(InviteCodec.encode(creatorKey)))
    }

    @Test
    fun `whitespace and newlines around token are tolerated`() {
        val invite = Invite("dropbox", "key", "tok", validUuid, "My World")
        val encoded = InviteCodec.encode(invite)
        assertEquals(invite, InviteCodec.decode("  \n\t $encoded \r\n "))
    }

    @Test
    fun `name is trimmed to 64 characters`() {
        val longName = "x".repeat(80)
        val invite = Invite("dropbox", "key", "tok", validUuid, longName)
        val decoded = InviteCodec.decode(InviteCodec.encode(invite))
        assertNotNull(decoded)
        assertEquals(64, decoded.name.length)
        assertEquals("x".repeat(64), decoded.name)
    }

    @Test
    fun `invalid inputs return null`() {
        assertNull(InviteCodec.decode(""))
        assertNull(InviteCodec.decode("   \n  "))
        assertNull(InviteCodec.decode("not an invite"))
        assertNull(InviteCodec.decode("other1:abc"))
        assertNull(InviteCodec.decode(InviteCodec.PREFIX))
        assertNull(InviteCodec.decode(InviteCodec.PREFIX + "!!!not-base64!!!"))

        val badJson = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{not valid json".toByteArray(Charsets.UTF_8))
        assertNull(InviteCodec.decode(InviteCodec.PREFIX + badJson))

        val badProvider = Invite("onedrive", "key", "tok", validUuid, "World")
        assertNull(InviteCodec.decode(InviteCodec.encode(badProvider)))

        val badUuid = Invite("dropbox", "key", "tok", "not-a-uuid", "World")
        assertNull(InviteCodec.decode(InviteCodec.encode(badUuid)))

        val nonCanonicalUuid = Invite("dropbox", "key", "tok", "1-2-3-4-5", "World")
        assertNull(InviteCodec.decode(InviteCodec.encode(nonCanonicalUuid)))

        val blankAppKey = Invite("dropbox", "   ", "tok", validUuid, "World")
        assertNull(InviteCodec.decode(InviteCodec.encode(blankAppKey)))

        val blankDropboxToken = Invite("dropbox", "key", "", validUuid, "World")
        assertNull(InviteCodec.decode(InviteCodec.encode(blankDropboxToken)))

        val missingFields = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"provider":"dropbox","cloudId":"$validUuid"}""".toByteArray(Charsets.UTF_8))
        assertNull(InviteCodec.decode(InviteCodec.PREFIX + missingFields))
    }

    @Test
    fun `trimToInvite cuts leftover text before a pasted invite`() {
        val code = InviteCodec.PREFIX + "abc"
        assertEquals(code, InviteCodec.trimToInvite("localhost$code"))
        assertEquals(code, InviteCodec.trimToInvite("  play.example.net:25565$code  "))
        assertNull(InviteCodec.trimToInvite(code))
        assertNull(InviteCodec.trimToInvite("localhost"))
        // A new invite pasted after an old one replaces it.
        assertEquals(InviteCodec.PREFIX + "new", InviteCodec.trimToInvite(InviteCodec.PREFIX + "old" + InviteCodec.PREFIX + "new"))
        assertNull(InviteCodec.trimToInvite(""))
    }
}
