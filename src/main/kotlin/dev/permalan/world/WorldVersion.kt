// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.world

import dev.hopline.compat.compoundOrEmpty
import dev.hopline.compat.mcVersionName
import dev.hopline.compat.readNbtFile
import dev.hopline.compat.stringOr
import dev.permalan.PermaLan
import net.minecraft.SharedConstants
import net.minecraft.nbt.CompoundTag
import java.nio.file.Files
import java.nio.file.Path

/** The Minecraft version a world was last saved with. [data] is its data version, [name] what players call it. */
data class WorldVersion(val data: Int, val name: String) {

    /** Whether both versions read and write the same worlds, so that nothing is lost or converted. */
    fun sameWorldsAs(other: WorldVersion): Boolean =
        data == other.data || SAME_WORLDS.any { name in it && other.name in it }

    companion object {
        /** Releases that play together (same network protocol) and write the same worlds. */
        private val SAME_WORLDS = listOf(setOf("1.20", "1.20.1"), setOf("1.21", "1.21.1"))

        fun running(): WorldVersion = WorldVersion(
            //? if >=1.21.6 {
            /*SharedConstants.getCurrentVersion().dataVersion().version(),
            *///?} else if >=1.18 {
            SharedConstants.getCurrentVersion().dataVersion.version,
            //?} else if >=1.14 || <1.13 {
            /*SharedConstants.getCurrentVersion().worldVersion,
            *///?} else
            /*1631,*/
            mcVersionName(),
        )

        /** Reads it from a [levelDat] file. Null when it does not say, or cannot be read. */
        fun of(levelDat: Path): WorldVersion? = try {
            if (!Files.isRegularFile(levelDat)) null else of(readNbtFile(levelDat))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read the Minecraft version of {}: {}", levelDat, e.toString())
            null
        }

        /** The same from the [bytes] of a level.dat; [tempDir] is where they are put for a moment. */
        fun of(bytes: ByteArray, tempDir: Path): WorldVersion? {
            val tmp = Files.createTempFile(tempDir, ".level-", ".dat")
            try {
                Files.write(tmp, bytes)
                return of(tmp)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        fun of(root: CompoundTag): WorldVersion? {
            val level = root.compoundOrEmpty("Data")
            val data = level.int("DataVersion")
            if (data <= 0) return beforeDataVersions(level)
            return WorldVersion(data, level.compoundOrEmpty("Version").stringOr("Name", "?"))
        }

        /**
         * Worlds have no data version before 1.9, whose first one is about 100: these numbers are ours. 1.8 added the
         * world border, which it always saves.
         */
        private fun beforeDataVersions(level: CompoundTag): WorldVersion? = when {
            level.contains("BorderSize") -> WorldVersion(8, "1.8.9")
            level.contains("LevelName") -> WorldVersion(7, "1.7.10")
            else -> null
        }

        private fun CompoundTag.int(key: String): Int =
            //? if >=1.21.5 {
            /*getIntOr(key, 0)
            *///?} else
            getInt(key)
    }
}
