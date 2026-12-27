// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.util

import dev.permalan.PermaLan
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

/**
 * Tells two PCs apart when both play with the same Minecraft UUID (same name on an offline launcher, or a
 * shared account). Published in the lease, so it reveals nothing about the PC: it is a hash with a random
 * part that is kept in the game folder.
 *
 * Friends often send each other their whole modpack folder, random part included, so the hash also covers
 * the PC's user, name and game path. If any of them changes, the only effect is that a lease this PC left
 * behind in a crash has to expire (2 minutes) before the world opens again.
 */
object PcId {
    fun load(file: Path, machine: String): String = hash(randomPart(file) + "\n" + machine)

    /** What tells this PC and game folder from a copy of the folder on another PC. */
    fun machine(gameDir: Path): String = listOf(
        System.getProperty("user.name"),
        System.getProperty("user.home"),
        System.getenv("COMPUTERNAME"),
        gameDir.toAbsolutePath().normalize().toString(),
    ).joinToString("\n") { it.orEmpty() }

    private fun randomPart(file: Path): String {
        try {
            if (Files.isRegularFile(file)) {
                val saved = String(Files.readAllBytes(file), Charsets.UTF_8).trim()
                if (saved.isNotEmpty()) return saved
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not read {}: {}", file, e.toString())
        }
        val created = UUID.randomUUID().toString()
        try {
            AtomicFiles.writeAtomic(file, created.toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            PermaLan.LOG.warn("Could not save {}; this PC gets another id next time: {}", file, e.toString())
        }
        return created
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}
