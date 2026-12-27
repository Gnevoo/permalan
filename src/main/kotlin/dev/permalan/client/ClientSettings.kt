// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import net.minecraft.client.Minecraft
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

private data class ClientSettingsData(
    val debugMode: Boolean = false,
    val updateWhilePlaying: Boolean = true,
)

object ClientSettings {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()

    // All are written under [lock]; reads after the first load are lock-free and never touch disk.
    // The settings are always written before [loaded] is set, so a reader that sees loaded=true sees the loaded value.
    @Volatile
    private var loaded = false

    @Volatile
    private var _debugMode = false

    @Volatile
    private var _updateWhilePlaying = true

    private fun configFile(): Path =
        Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("permalan-client.json")

    var debugMode: Boolean
        get() {
            if (loaded) return _debugMode
            return synchronized(lock) {
                ensureLoaded()
                _debugMode
            }
        }
        set(value) {
            synchronized(lock) {
                ensureLoaded()
                if (_debugMode != value) {
                    _debugMode = value
                    saveLocked()
                }
            }
        }

    /** Whether this PC keeps its copy of a permanent world up to date while playing in it as a guest. */
    var updateWhilePlaying: Boolean
        get() {
            if (loaded) return _updateWhilePlaying
            return synchronized(lock) {
                ensureLoaded()
                _updateWhilePlaying
            }
        }
        set(value) {
            synchronized(lock) {
                ensureLoaded()
                if (_updateWhilePlaying != value) {
                    _updateWhilePlaying = value
                    saveLocked()
                }
            }
        }

    private fun ensureLoaded() {
        if (loaded) return
        try {
            loadLocked()
        } finally {
            loaded = true
        }
    }

    private fun loadLocked() {
        val file = configFile()
        if (!Files.exists(file)) return
        try {
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                val parsed = gson.fromJson(reader, ClientSettingsData::class.java)
                if (parsed != null) {
                    _debugMode = parsed.debugMode
                    _updateWhilePlaying = parsed.updateWhilePlaying
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to read client settings from {}", file, e)
        }
    }

    private fun saveLocked() {
        val file = configFile()
        try {
            AtomicFiles.writeAtomic(file, gson.toJson(ClientSettingsData(_debugMode, _updateWhilePlaying)))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to save client settings to {}", file, e)
        }
    }
}
