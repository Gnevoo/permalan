// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.cloud.LocalFolderBackend
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
//? if >=1.16
import net.minecraft.network.chat.TextColor
//? if >=1.20.2 {
import net.minecraft.network.chat.contents.PlainTextContents
//?} else if >=1.19 {
/*import net.minecraft.network.chat.contents.LiteralContents as PlainTextContents
*///?}
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerAppearanceTest {

    @TempDir
    lateinit var tmp: Path

    private data class StyledPart(val text: String, val style: Style)

    private fun color(format: ChatFormatting) =
        //? if >=1.16 {
        TextColor.fromLegacyFormat(format)
        //?} else
        /*format*/

    private fun flatten(component: Component): List<StyledPart> {
        val out = ArrayList<StyledPart>()
        collect(component, Style.EMPTY, out)
        return out
    }

    private fun collect(component: Component, parent: Style, out: MutableList<StyledPart>) {
        //? if >=1.16 {
        val style = component.style.applyTo(parent)
        //?} else
        /*val style = component.style // it asks its parent's by itself*/
        //? if >=1.19 {
        val text = (component.contents as? PlainTextContents)?.text()
        //?} else
        /*val text = (component as? net.minecraft.network.chat.TextComponent)?.text*/
        if (!text.isNullOrEmpty()) out.add(StyledPart(text, style))
        for (sibling in component.siblings) collect(sibling, style, out)
    }

    private fun imageBytes(width: Int, height: Int, type: Int, format: String): ByteArray {
        val image = BufferedImage(width, height, type)
        val g = image.createGraphics()
        g.color = Color.RED
        g.fillRect(0, 0, width, height)
        // A centred square, which is what the centre crop of a 100x50 image keeps.
        val side = minOf(width, height)
        val left = (width - side) / 2
        val blueWidth = side / 2
        g.color = Color.BLUE
        g.fillRect(left + (side - blueWidth) / 2, (height - side) / 2 + (side - blueWidth) / 2, blueWidth, blueWidth)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(image, format, out)
        return out.toByteArray()
    }

    @Test
    fun `formatMotd applies colors and bold`() {
        val component = ServerAppearance.formatMotd("&aHello &lWorld&r!")
        assertEquals("Hello World!", component.string)
        val parts = flatten(component)
        assertEquals(listOf("Hello ", "World", "!"), parts.map { it.text })
        assertEquals(color(ChatFormatting.GREEN), parts[0].style.color)
        assertFalse(parts[0].style.isBold)
        assertEquals(color(ChatFormatting.GREEN), parts[1].style.color)
        assertTrue(parts[1].style.isBold)
        assertNull(parts[2].style.color)
        assertFalse(parts[2].style.isBold)
    }

    @Test
    fun `formatMotd supports all formatting codes and resets styles`() {
        val styled = ServerAppearance.formatMotd("&cRed &9Blue")
        val colors = flatten(styled)
        assertEquals(listOf("Red ", "Blue"), colors.map { it.text })
        assertEquals(color(ChatFormatting.RED), colors[0].style.color)
        assertEquals(color(ChatFormatting.BLUE), colors[1].style.color)

        val formatting = flatten(ServerAppearance.formatMotd("&lB&oI&nU&mS&kO&rN"))
        assertEquals(listOf("B", "I", "U", "S", "O", "N"), formatting.map { it.text })
        assertTrue(formatting[0].style.isBold)
        assertTrue(formatting[1].style.isBold && formatting[1].style.isItalic)
        assertTrue(formatting[2].style.isUnderlined)
        assertTrue(formatting[3].style.isStrikethrough)
        assertTrue(formatting[4].style.isObfuscated)
        assertFalse(formatting[5].style.isBold || formatting[5].style.isObfuscated)

        // Legacy colours clear bold.
        val reset = flatten(ServerAppearance.formatMotd("&l&aX"))
        assertEquals("X", reset.single().text)
        assertEquals(color(ChatFormatting.GREEN), reset.single().style.color)
        assertFalse(reset.single().style.isBold)
    }

    @Test
    fun `formatMotd keeps unknown codes and lone ampersands as text`() {
        assertEquals("&zA&q &", ServerAppearance.formatMotd("&zA&q &").string)
        assertEquals("&Hi", ServerAppearance.formatMotd("&&aHi").string)
        assertEquals("", ServerAppearance.formatMotd("").string)
    }

    @Test
    fun `visibleLength ignores codes and counts everything else`() {
        assertEquals(11, ServerAppearance.visibleLength("&aHello &lWorld"))
        assertEquals(0, ServerAppearance.visibleLength("&a&l&r"))
        assertEquals(0, ServerAppearance.visibleLength(""))
        assertEquals(4, ServerAppearance.visibleLength("&zHi"))
        assertEquals(3, ServerAppearance.visibleLength("&&aHi"))
        assertEquals(6, ServerAppearance.visibleLength("&zHi &"))
    }

    @Test
    fun `normalizeIcon center-crops a 100x50 png to a 64x64 png`() {
        val source = imageBytes(100, 50, BufferedImage.TYPE_INT_ARGB, "png")
        val normalized = ServerAppearance.normalizeIcon(source)

        val magic = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in magic.indices) assertEquals(magic[i], normalized[i].toInt() and 0xFF, "PNG signature byte $i")

        val out = assertNotNull(ImageIO.read(ByteArrayInputStream(normalized)))
        assertEquals(64, out.width)
        assertEquals(64, out.height)

        // Centre of the crop is the blue square, the corner is the red background.
        val center = out.getRGB(32, 32)
        val corner = out.getRGB(1, 1)
        val centerR = center shr 16 and 0xFF
        val centerB = center and 0xFF
        val cornerR = corner shr 16 and 0xFF
        val cornerB = corner and 0xFF
        assertTrue(centerB > centerR, "centre should be blue")
        assertTrue(cornerR > cornerB, "corner should be red")
    }

    @Test
    fun `normalizeIcon accepts jpeg input`() {
        val source = imageBytes(100, 50, BufferedImage.TYPE_INT_RGB, "jpg")
        val normalized = ServerAppearance.normalizeIcon(source)
        assertEquals(0x89, normalized[0].toInt() and 0xFF)
        val out = assertNotNull(ImageIO.read(ByteArrayInputStream(normalized)))
        assertEquals(64, out.width)
        assertEquals(64, out.height)
    }

    @Test
    fun `normalizeIcon rejects unreadable bytes`() {
        assertFailsWith<IllegalArgumentException> { ServerAppearance.normalizeIcon(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { ServerAppearance.normalizeIcon("not an image".toByteArray()) }
        assertFailsWith<IllegalArgumentException> { ServerAppearance.normalizeIcon(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) }
    }

    @Test
    fun `sha256Hex matches known vectors`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ServerAppearance.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ServerAppearance.sha256Hex(ByteArray(0)),
        )
    }

    @Test
    fun `uploadIcon stores the icon in the cloud and iconFor downloads and caches it`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))
        val png = ServerAppearance.normalizeIcon(imageBytes(100, 50, BufferedImage.TYPE_INT_ARGB, "png"))
        val cloudId = "world-icon-1"

        val hash = ServerAppearance.uploadIcon(backend, cloudId, png)
        assertEquals(ServerAppearance.sha256Hex(png), hash)
        val remote = assertNotNull(backend.readSmall("worlds/$cloudId/icon.png"))
        assertTrue(remote.bytes.contentEquals(png))

        val gameDir = tmp.resolve("game")
        val downloaded = assertNotNull(ServerAppearance.iconFor(backend, cloudId, hash, gameDir))
        assertTrue(downloaded.contentEquals(png))
        val cache = gameDir.resolve("permalan-cache").resolve(cloudId).resolve("icon-$hash.png")
        assertTrue(Files.isRegularFile(cache))
        assertTrue(Files.readAllBytes(cache).contentEquals(png))

        // Once cached, the icon is served even without the remote copy.
        backend.delete("worlds/$cloudId/icon.png")
        val cached = assertNotNull(ServerAppearance.iconFor(backend, cloudId, hash, gameDir))
        assertTrue(cached.contentEquals(png))

        // Another hash is neither in the cache nor in the cloud.
        assertNull(ServerAppearance.iconFor(backend, cloudId, ServerAppearance.sha256Hex(ByteArray(1)), tmp.resolve("game2")))
        // Invalid hashes are rejected (also avoids path tricks).
        assertNull(ServerAppearance.iconFor(backend, cloudId, "../../evil", gameDir))
    }

    @Test
    fun `iconFor returns null when the remote bytes do not match the hash`() {
        val backend = LocalFolderBackend(tmp.resolve("cloud"))
        val png = ServerAppearance.normalizeIcon(imageBytes(30, 30, BufferedImage.TYPE_INT_ARGB, "png"))
        ServerAppearance.uploadIcon(backend, "w", png)
        val wrong = "0".repeat(64)
        assertNull(ServerAppearance.iconFor(backend, "w", wrong, tmp.resolve("game")))
        assertNull(ServerAppearance.iconFor(backend, "absent", ServerAppearance.sha256Hex(png), tmp.resolve("game")))
    }

    @Test
    fun `normalizeMotdLine trims, clamps visible and raw length, and keeps codes`() {
        assertEquals("&aHello", ServerAppearance.normalizeMotdLine("  &aHello  "))
        assertEquals("line1 line2", ServerAppearance.normalizeMotdLine("line1\nline2"))

        val long = ServerAppearance.normalizeMotdLine("&a" + "x".repeat(80))
        assertEquals(ServerAppearance.MAX_MOTD_VISIBLE, ServerAppearance.visibleLength(long))
        assertTrue(long.startsWith("&a"))
        assertEquals(2 + ServerAppearance.MAX_MOTD_VISIBLE, long.length)

        val rawHeavy = ServerAppearance.normalizeMotdLine("&l".repeat(150))
        assertTrue(rawHeavy.length <= 200)
        assertEquals(0, ServerAppearance.visibleLength(rawHeavy))
        assertEquals(200, rawHeavy.length)
    }
}
