// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.config

import com.google.gson.GsonBuilder
import dev.permalan.PermaLan
import dev.permalan.cloud.gboxes.BoxWorld
import dev.permalan.invite.Invite
import dev.permalan.util.AtomicFiles
import dev.permalan.world.StopPermanence
import dev.hopline.util.Hashing
import dev.hopline.util.toHex
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

data class CloudAccount(
    val id: String,            // UUID string, generated on save
    val provider: String,      // "dropbox"
    val appKey: String,
    val refreshToken: String,
    val label: String,         // human label, e.g. "Dropbox"
    val createdAt: Long,       // epoch millis
    /**
     * Received inside an invite: it is the world owner's credential, usable only for the world it came with.
     * Never offered for new worlds or added clouds ([PermaLanStore.ownAccounts]). Old files have no field: false.
     */
    val fromInvite: Boolean = false,
) {
    /** Not one that came in an invite, nor a folder that somebody else shared through Google. */
    val isOwn: Boolean get() = !fromInvite && (provider != BoxWorld.PROVIDER || BoxWorld.isCreatorKey(appKey))

    /** Never prints the app key or refresh token (accounts end up in logs and exception messages). */
    override fun toString(): String =
        "CloudAccount(id=$id, provider=$provider, label=$label, createdAt=$createdAt, appKey=***, refreshToken=***)"
}

data class WorldBinding(
    val levelId: String,       // world folder name
    val accountId: String,
    val enabledAt: Long,       // epoch millis
    val cloudId: String? = null,
    /**
     * Whether this PC made the world permanent, rather than joined it. Kept when the world changes its folder, as it
     * does each time it comes back from another host. Null: noted by a version that did not know this.
     */
    val createdHere: Boolean? = null,
)

private data class AccountsFile(
    val version: Int = 1,
    val accounts: List<CloudAccount> = emptyList(),
)

class PermaLanStore(private val baseDir: Path) {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val accountsFile: Path = baseDir.resolve("accounts.json")
    private val worldsDir: Path = baseDir.resolve("worlds")

    @Synchronized
    fun accounts(): List<CloudAccount> {
        if (!Files.exists(accountsFile)) return emptyList()
        return try {
            Files.newBufferedReader(accountsFile, StandardCharsets.UTF_8).use { reader ->
                val parsed = gson.fromJson(reader, AccountsFile::class.java)
                val list: List<CloudAccount>? = parsed?.accounts
                if (list == null) {
                    PermaLan.LOG.warn("Invalid accounts file format at {}", accountsFile)
                    emptyList()
                } else {
                    list
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to read accounts from {}", accountsFile, e)
            emptyList()
        }
    }

    @Synchronized
    fun addAccount(provider: String, appKey: String, refreshToken: String, label: String): CloudAccount {
        val current = accounts()
        val existing = current.find { it.provider == provider && it.appKey == appKey }
        val saved: CloudAccount
        val updated: List<CloudAccount>
        if (existing != null) {
            saved = existing.copy(refreshToken = refreshToken, label = label, fromInvite = false)
            updated = current.map { if (it.id == existing.id) saved else it }
        } else {
            saved = CloudAccount(
                id = UUID.randomUUID().toString(),
                provider = provider,
                appKey = appKey,
                refreshToken = refreshToken,
                label = label,
                createdAt = System.currentTimeMillis(),
            )
            updated = current + saved
        }
        writeAtomic(accountsFile, gson.toJson(AccountsFile(version = 1, accounts = updated)))
        return saved
    }

    /** The player's own clouds: those it connected itself, never ones that arrived in an invite. */
    @Synchronized
    fun ownAccounts(): List<CloudAccount> = accounts().filter { it.isOwn }

    /**
     * Saves the credential carried by an invite, marked [CloudAccount.fromInvite]. When the player already has the
     * same cloud as its own account, that one is reused unchanged (never downgraded to an invite account).
     */
    @Synchronized
    fun addInviteAccount(provider: String, appKey: String, refreshToken: String, label: String): CloudAccount {
        val current = accounts()
        val own = current.find { it.provider == provider && it.appKey == appKey && !it.fromInvite }
        if (own != null) return own
        val existing = current.find { it.provider == provider && it.appKey == appKey && it.fromInvite }
        val saved = existing?.copy(refreshToken = refreshToken, label = label) ?: CloudAccount(
            id = UUID.randomUUID().toString(),
            provider = provider,
            appKey = appKey,
            refreshToken = refreshToken,
            label = label,
            createdAt = System.currentTimeMillis(),
            fromInvite = true,
        )
        val updated = if (existing != null) current.map { if (it.id == existing.id) saved else it } else current + saved
        writeAtomic(accountsFile, gson.toJson(AccountsFile(version = 1, accounts = updated)))
        return saved
    }

    @Synchronized
    fun account(id: String): CloudAccount? = accounts().find { it.id == id }

    /** Removes the account [id] from accounts.json. Returns false when there is no such account. */
    @Synchronized
    fun removeAccount(id: String): Boolean {
        val current = accounts()
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return false
        writeAtomic(accountsFile, gson.toJson(AccountsFile(version = 1, accounts = updated)))
        return true
    }

    private val guestWorldsFile: Path = baseDir.resolve("guest-worlds.json")

    private fun guestWorlds(): Map<String, String> = try {
        if (!Files.exists(guestWorldsFile)) emptyMap() else
            Files.newBufferedReader(guestWorldsFile, StandardCharsets.UTF_8).use { reader ->
                @Suppress("UNCHECKED_CAST")
                (gson.fromJson(reader, Map::class.java) as? Map<String, String>).orEmpty()
            }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to read {}", guestWorldsFile, e)
        emptyMap()
    }

    /** Remembers which saved account reaches [cloudId], for a guest who joined with an invite. */
    @Synchronized
    fun rememberGuestWorld(cloudId: String, accountId: String) {
        val current = guestWorlds()
        if (current[cloudId] == accountId) return
        writeAtomic(guestWorldsFile, gson.toJson(current + (cloudId to accountId)))
    }

    /**
     * World [cloudId] was found to have moved to another main cloud: this PC follows it there. Whoever plays
     * somebody else's world does not become its owner because it has moved.
     */
    @Synchronized
    fun followMovedWorld(cloudId: String, provider: String, appKey: String, refreshToken: String, label: String) {
        val own = accountForCloud(cloudId)?.let { account(it) }?.isOwn == true
        val account = if (own) addAccount(provider, appKey, refreshToken, label)
        else addInviteAccount(provider, appKey, refreshToken, label)
        rememberGuestWorld(cloudId, account.id)
        bindingForCloud(cloudId)?.let { bindRemote(it.levelId, account.id, cloudId) }
    }

    private val hiddenServersFile: Path = baseDir.resolve("server-list-hidden.json")

    /** Cloud ids of permanent worlds the player removed from the server list; they are not re-added. */
    @Synchronized
    fun hiddenFromServerList(): Set<String> = try {
        if (!Files.exists(hiddenServersFile)) emptySet() else
            Files.newBufferedReader(hiddenServersFile, StandardCharsets.UTF_8).use { reader ->
                gson.fromJson(reader, Array<String>::class.java)?.toSet() ?: emptySet()
            }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to read {}", hiddenServersFile, e)
        emptySet()
    }

    @Synchronized
    fun setHiddenFromServerList(cloudId: String, hidden: Boolean) {
        val current = hiddenFromServerList()
        val next = if (hidden) current + cloudId else current - cloudId
        if (next != current) writeAtomic(hiddenServersFile, gson.toJson(next.sorted()))
    }

    private val pendingMovesFile: Path = baseDir.resolve("pending-moves.json")

    private fun pendingMoves(): Map<String, String> = try {
        if (!Files.exists(pendingMovesFile)) emptyMap() else
            Files.newBufferedReader(pendingMovesFile, StandardCharsets.UTF_8).use { reader ->
                @Suppress("UNCHECKED_CAST")
                (gson.fromJson(reader, Map::class.java) as? Map<String, String>).orEmpty()
            }
    } catch (e: Exception) {
        PermaLan.LOG.warn("Failed to read {}", pendingMovesFile, e)
        emptyMap()
    }

    /** The account world [cloudId] moves to the next time this PC hosts it; null when no move is pending. */
    @Synchronized
    fun pendingMove(cloudId: String): String? = pendingMoves()[cloudId]

    /** Schedules (or with null cancels) moving world [cloudId] to the main cloud of [accountId]. */
    @Synchronized
    fun setPendingMove(cloudId: String, accountId: String?) {
        val current = pendingMoves()
        val next = if (accountId == null) current - cloudId else current + (cloudId to accountId)
        if (next != current) writeAtomic(pendingMovesFile, gson.toJson(next))
    }

    /** The saved account that reaches [cloudId]: a world this PC hosted, or one it joined with an invite. */
    @Synchronized
    fun accountForCloud(cloudId: String): String? =
        (bindingForCloud(cloudId)?.accountId ?: guestWorlds()[cloudId])?.takeIf { account(it) != null }

    @Synchronized
    fun binding(levelId: String): WorldBinding? {
        val file = worldFile(levelId)
        if (!Files.exists(file)) return null
        return try {
            Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                gson.fromJson(reader, WorldBinding::class.java)
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to read world binding from {}", file, e)
            null
        }
    }

    @Synchronized
    fun bind(levelId: String, accountId: String): WorldBinding {
        val binding = WorldBinding(
            levelId = levelId,
            accountId = accountId,
            enabledAt = System.currentTimeMillis(),
            cloudId = UUID.randomUUID().toString(),
            createdHere = true,
        )
        writeAtomic(worldFile(levelId), gson.toJson(binding))
        return binding
    }

    @Synchronized
    fun bindRemote(levelId: String, accountId: String, cloudId: String): WorldBinding {
        val binding = WorldBinding(
            levelId = levelId,
            accountId = accountId,
            enabledAt = System.currentTimeMillis(),
            cloudId = cloudId,
            createdHere = (binding(levelId)?.takeIf { it.cloudId == cloudId } ?: bindingForCloud(cloudId))?.let { createdHere(it) }
                ?: !StopPermanence.wasDownloaded(levelId, cloudId),
        )
        writeAtomic(worldFile(levelId), gson.toJson(binding))
        return binding
    }

    private fun createdHere(world: WorldBinding): Boolean =
        world.createdHere ?: !StopPermanence.wasDownloaded(world.levelId, world.cloudId.orEmpty())

    /** Whether the player may delete the cloud copy of [levelId]: see [StopPermanence.mayDeleteCloud]. */
    @Synchronized
    fun mayDeleteCloud(levelId: String): Boolean {
        val world = binding(levelId) ?: return false
        return StopPermanence.mayDeleteCloud(account(world.accountId), levelId, world.cloudId.orEmpty(), createdHere(world))
    }

    @Synchronized
    fun bindingForCloud(cloudId: String): WorldBinding? {
        if (!Files.isDirectory(worldsDir)) return null
        Files.newDirectoryStream(worldsDir, "*.json").use { stream ->
            for (file in stream) {
                if (!Files.isRegularFile(file)) continue
                val parsed = try {
                    Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                        gson.fromJson(reader, WorldBinding::class.java)
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to read world binding from {}", file, e)
                    null
                }
                if (parsed?.cloudId == cloudId) return parsed
            }
        }
        return null
    }

    /** How many local world bindings belong to [accountId]. */
    @Synchronized
    fun worldsUsing(accountId: String): Int {
        if (!Files.isDirectory(worldsDir)) return 0
        var count = 0
        try {
            Files.newDirectoryStream(worldsDir, "*.json").use { stream ->
                for (file in stream) {
                    if (!Files.isRegularFile(file)) continue
                    val parsed = try {
                        Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                            gson.fromJson(reader, WorldBinding::class.java)
                        }
                    } catch (e: Exception) {
                        PermaLan.LOG.warn("Failed to read world binding from {}", file, e)
                        null
                    } ?: continue
                    if (parsed.accountId == accountId) count++
                }
            }
        } catch (e: Exception) {
            PermaLan.LOG.warn("Failed to list world bindings in {}", worldsDir, e)
        }
        return count
    }

    /** Worlds this PC can join again with one click: (levelId, cloudId) bindings with a valid account. */
    @Synchronized
    /**
     * The world folder in [savesDir] bound to [cloudId], if it still exists: the local copy of a
     * permanent world. Used to open a world that was never uploaded (B48), so its creator is not
     * locked out when it is reached from the server list.
     */
    fun localLevelForCloud(cloudId: String, savesDir: Path): String? {
        val levelId = bindingForCloud(cloudId)?.levelId?.takeIf { it.isNotBlank() } ?: return null
        val base = savesDir.toAbsolutePath().normalize()
        val dir = base.resolve(levelId).normalize()
        if (dir.parent != base || !Files.isDirectory(dir)) return null
        return levelId
    }

    fun knownRemoteWorlds(): List<Pair<String, String>> {
        if (!Files.isDirectory(worldsDir)) return emptyList()
        val result = mutableListOf<Pair<String, String>>()
        Files.newDirectoryStream(worldsDir, "*.json").use { stream ->
            for (file in stream) {
                if (!Files.isRegularFile(file)) continue
                val parsed = try {
                    Files.newBufferedReader(file, StandardCharsets.UTF_8).use { reader ->
                        gson.fromJson(reader, WorldBinding::class.java)
                    }
                } catch (e: Exception) {
                    PermaLan.LOG.warn("Failed to read world binding from {}", file, e)
                    null
                } ?: continue
                val cloudId = parsed.cloudId?.takeIf { it.isNotBlank() } ?: continue
                if (account(parsed.accountId) == null) continue
                result.add(parsed.levelId to cloudId)
            }
        }
        return result
    }

    @Synchronized
    fun inviteFor(levelId: String, worldName: String): Invite? {
        val binding = binding(levelId) ?: return null
        val cloudId = binding.cloudId?.takeIf { it.isNotBlank() } ?: return null
        val account = account(binding.accountId) ?: return null
        return if (account.provider == "gboxes") {
            // The invite carries only the member key and no token: each friend signs in with its own Google account.
            Invite(
                provider = "gboxes",
                appKey = dev.permalan.cloud.gboxes.BoxWorld.memberKey(dev.permalan.cloud.gboxes.BoxWorld.indexIdOf(account.appKey)),
                refreshToken = "",
                cloudId = cloudId,
                name = worldName,
            )
        } else {
            Invite(
                provider = account.provider,
                appKey = account.appKey,
                refreshToken = account.refreshToken,
                cloudId = cloudId,
                name = worldName,
            )
        }
    }

    @Synchronized
    fun ensureCloudId(levelId: String): WorldBinding? {
        val existing = binding(levelId) ?: return null
        if (existing.cloudId != null) return existing
        val updated = existing.copy(cloudId = UUID.randomUUID().toString())
        writeAtomic(worldFile(levelId), gson.toJson(updated))
        return updated
    }

    @Synchronized
    fun unbind(levelId: String): Boolean = Files.deleteIfExists(worldFile(levelId))

    private fun worldFile(levelId: String): Path {
        val safe = levelId.replace(INVALID_FILENAME_CHARS, "_")
        val hash = Hashing.sha256(levelId.toByteArray(StandardCharsets.UTF_8)).copyOf(4).toHex()
        return worldsDir.resolve("$safe-$hash.json")
    }

    private fun writeAtomic(file: Path, content: String) = AtomicFiles.writeAtomic(file, content)

    private companion object {
        val INVALID_FILENAME_CHARS = Regex("[^A-Za-z0-9._-]")
    }
}
