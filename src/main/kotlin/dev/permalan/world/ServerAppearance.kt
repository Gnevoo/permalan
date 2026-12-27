// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.permalan.PermaLan
import dev.permalan.cloud.StorageBackend
import dev.permalan.util.AtomicFiles
import dev.hopline.util.Hashing
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Server appearance of a PermaLAN world: the two MOTD lines (with '&' formatting codes) and the
 * 64x64 server icon stored in the cloud as `worlds/<cloudId>/icon.png`.
 */
object ServerAppearance {
    const val MAX_MOTD_VISIBLE = 59
    const val ICON_PATH_SUFFIX = "icon.png"          // full path: "worlds/$cloudId/icon.png"
    const val ICON_SIZE = 64
    internal const val MAX_MOTD_RAW = 200
    private val HASH_REGEX = Regex("^[0-9a-f]{64}$")

    /** '&x' codes → styled Component (only 0-9a-f colors and k,l,m,n,o,r). Unknown codes are kept as text. */
    fun formatMotd(line: String): Component {
        if (line.isEmpty()) return Component.empty()
        val result = Component.empty()
        var style: Style = Style.EMPTY
        val text = StringBuilder()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '&' && i + 1 < line.length) {
                val formatting = ChatFormatting.getByCode(line[i + 1])
                if (formatting != null) {
                    if (text.isNotEmpty()) {
                        result.append(Component.literal(text.toString()).withStyle(style))
                        text.setLength(0)
                    }
                    // Legacy semantics: a colour code clears bold/italic/..., 'r' resets everything.
                    style = style.applyLegacyFormat(formatting)
                    i += 2
                    continue
                }
            }
            text.append(c)
            i++
        }
        if (text.isNotEmpty()) result.append(Component.literal(text.toString()).withStyle(style))
        return result
    }

    /** Visible length of a line (codes not counted). */
    fun visibleLength(line: String): Int {
        var visible = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '&' && i + 1 < line.length && ChatFormatting.getByCode(line[i + 1]) != null) {
                i += 2
                continue
            }
            visible++
            i++
        }
        return visible
    }

    /** Any image bytes (PNG/JPG that NativeImage can read) → center-cropped square, scaled to 64x64, PNG bytes. Throws IllegalArgumentException on unreadable input. */
    fun normalizeIcon(bytes: ByteArray): ByteArray {
        val source: BufferedImage = try {
            ImageIO.read(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw IllegalArgumentException("Unreadable image: ${e.message}", e)
        } ?: throw IllegalArgumentException("Unreadable image")
        val side = minOf(source.width, source.height)
        if (side <= 0) throw IllegalArgumentException("Empty image")
        val x = (source.width - side) / 2
        val y = (source.height - side) / 2
        val target = BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB)
        val g = target.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(source, 0, 0, ICON_SIZE, ICON_SIZE, x, y, x + side, y + side, null)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        if (!ImageIO.write(target, "png", out)) throw IllegalArgumentException("Could not encode PNG")
        return out.toByteArray()
    }

    fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    /** Uploads [png] (already normalized) to the cloud icon path, returns its hash. */
    fun uploadIcon(backend: StorageBackend, cloudId: String, png: ByteArray): String {
        val tmp = Files.createTempFile("permalan-icon-", ".png")
        try {
            Files.write(tmp, png)
            backend.upload(iconPath(cloudId), tmp)
        } finally {
            Files.deleteIfExists(tmp)
        }
        return sha256Hex(png)
    }

    /** Icon bytes for [hash]: local cache <gameDir>/permalan-cache/<cloudId>/icon-<hash>.png, else download (readSmall) and cache; null if absent/failed. */
    fun iconFor(backend: StorageBackend, cloudId: String, hash: String, gameDir: Path): ByteArray? {
        val normalizedHash = normalizeIconHash(hash) ?: return null
        val cache = cacheFile(gameDir, cloudId, normalizedHash)
        try {
            if (Files.isRegularFile(cache)) return Files.readAllBytes(cache)
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read cached world icon: {}", e.message)
        }
        return try {
            val remote = backend.readSmall(iconPath(cloudId)) ?: return null
            if (sha256Hex(remote.bytes) != normalizedHash) {
                PermaLan.LOG.warn("World icon in the cloud does not match hash {}", normalizedHash)
                return null
            }
            try {
                AtomicFiles.writeAtomic(cache, remote.bytes)
            } catch (e: Exception) {
                PermaLan.LOG.warn("Could not cache world icon: {}", e.message)
            }
            remote.bytes
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not download world icon: {}", e.message)
            null
        }
    }

    /** Full cloud path of the world icon. */
    fun iconPath(cloudId: String): String = "worlds/$cloudId/$ICON_PATH_SUFFIX"

    internal fun cacheFile(gameDir: Path, cloudId: String, hash: String): Path =
        gameDir.resolve("permalan-cache").resolve(cloudId).resolve("icon-$hash.png")

    /**
     * Normalizes a MOTD line: trims it, replaces line breaks by spaces and enforces the raw (200) and
     * visible (59) length limits without cutting a formatting code in half.
     */
    internal fun normalizeMotdLine(raw: String): String {
        val cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim()
        val out = StringBuilder(minOf(cleaned.length, MAX_MOTD_RAW))
        var visible = 0
        var i = 0
        while (i < cleaned.length && visible < MAX_MOTD_VISIBLE) {
            val c = cleaned[i]
            if (c == '&' && i + 1 < cleaned.length && ChatFormatting.getByCode(cleaned[i + 1]) != null) {
                if (out.length + 2 > MAX_MOTD_RAW) break
                out.append(c).append(cleaned[i + 1])
                i += 2
                continue
            }
            if (out.length + 1 > MAX_MOTD_RAW) break
            out.append(c)
            visible++
            i++
        }
        return out.toString().trim()
    }

    /** Accepts sha256 hex (lower or upper case); returns it lowercase, or null if it is not a sha256 hash. */
    internal fun normalizeIconHash(raw: String?): String? {
        if (raw == null) return null
        val normalized = raw.trim().lowercase(java.util.Locale.ROOT)
        return normalized.takeIf { HASH_REGEX.matches(it) }
    }
}
